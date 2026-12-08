import { DurableObject } from "cloudflare:workers";
import type { DeviceInput, Preferences } from "./api";
import { notificationTargets, WATCHED_KINDS, type NotificationType } from "./classify";
import { fcmOutcome, retryDelaySeconds, type FcmOutcome } from "./delivery";
import { FcmAuth, parseServiceAccount, type Fetcher } from "./fcm";
import { buildFcmMessage, type Delivery } from "./message";
import { isEventShape, verifyEvent, type NostrEvent } from "./nostr";
import { MAX_EVENT_AGE_S, RelaySlot, type RelaySlotHost, type RelaySlotStats } from "./relay-slot";
import { nextAlarmAt } from "./schedule";

const SECOND = 1000;
const MINUTE = 60 * SECOND;

const RESUBSCRIBE_DEBOUNCE_MS = 2 * SECOND;

/** Events dated further ahead than this are ignored (design §8.3). */
const MAX_FUTURE_S = 600;
const RECENT_IDS_MAX = 5000;

/** Stay under the free plan's 50 external subrequests per invocation. */
const SEND_BATCH = 40;
const FCM_UNAVAILABLE_BACKOFF_MS = 1 * MINUTE;
const CLEANUP_INTERVAL_MS = 10 * MINUTE;
/**
 * Sent rows stay until no relay could still hand us the event: a relay that was down replays from its own
 * cursor, but never anything older than MAX_EVENT_AGE_S, which onEvent drops anyway.
 */
const SENT_RETENTION_MS = MAX_EVENT_AGE_S * SECOND + 10 * MINUTE;
const UNSENT_MAX_AGE_MS = 60 * MINUTE;
const DISABLED_DEVICE_RETENTION_MS = 24 * 60 * MINUTE;
const STALE_DEVICE_MS = 90 * 24 * 60 * MINUTE;
const MAX_DEVICES_PER_PUBKEY = 10;

export interface AuthProof {
  pubkey: string;
  eventId: string;
  /** Epoch seconds after which the auth event can no longer be replayed. */
  expiresAt: number;
}

/** Proof for operations on an existing device: NIP-98, or knowing its registered FCM token. */
export type DeviceAuth = ({ kind: "nip98" } & AuthProof) | { kind: "push_token"; pushToken: string };

export interface ApiResult {
  status: number;
  body: unknown;
}

export interface WatcherStats {
  /** True when at least one relay is connected. */
  connected: boolean;
  relays: RelaySlotStats[];
  watchedPubkeys: number;
  devices: number;
  outboxPending: number;
  nextOutboxAt: number | null;
  oldestPendingAt: number | null;
  counters: Record<string, number>;
}

interface DeviceTarget {
  deviceId: string;
  prefs: Preferences;
}

const PREF_COLUMN: Record<NotificationType, string> = {
  mention: "notify_mentions",
  reply: "notify_replies",
  reaction: "notify_reactions",
  repost: "notify_reposts",
};

const PREF_FOR_TYPE: Record<NotificationType, keyof Preferences> = {
  mention: "mentions",
  reply: "replies",
  reaction: "reactions",
  repost: "reposts",
};

const SCHEMA = `
CREATE TABLE IF NOT EXISTS devices (
  device_id         TEXT PRIMARY KEY,
  pubkey            TEXT NOT NULL,
  platform          TEXT NOT NULL CHECK (platform IN ('ios', 'android')),
  push_token        TEXT NOT NULL,
  locale            TEXT NOT NULL DEFAULT 'ja-JP',
  notify_mentions   INTEGER NOT NULL DEFAULT 1,
  notify_replies    INTEGER NOT NULL DEFAULT 1,
  notify_reactions  INTEGER NOT NULL DEFAULT 1,
  notify_reposts    INTEGER NOT NULL DEFAULT 1,
  enabled           INTEGER NOT NULL DEFAULT 1,
  created_at        INTEGER NOT NULL,
  updated_at        INTEGER NOT NULL,
  last_seen_at      INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS devices_pubkey_idx ON devices(pubkey);
CREATE INDEX IF NOT EXISTS devices_token_idx ON devices(push_token);

CREATE TABLE IF NOT EXISTS relay_cursors (
  relay_url      TEXT PRIMARY KEY,
  covered_until  INTEGER NOT NULL,
  updated_at     INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE IF NOT EXISTS auth_dedup (
  event_id    TEXT PRIMARY KEY,
  expires_at  INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE IF NOT EXISTS delivery_outbox (
  event_id         TEXT NOT NULL,
  device_id        TEXT NOT NULL,
  payload_json     TEXT NOT NULL,
  attempts         INTEGER NOT NULL DEFAULT 0,
  next_attempt_at  INTEGER NOT NULL,
  sent_at          INTEGER,
  created_at       INTEGER NOT NULL,
  PRIMARY KEY (event_id, device_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS delivery_outbox_due_idx ON delivery_outbox(next_attempt_at) WHERE sent_at IS NULL;
`;

/** RELAY_URLS (comma separated, duplicates dropped). */
function relayUrls(env: Env): string[] {
  const raw: string = env.RELAY_URLS ?? "";
  const urls = raw.split(",").map((u) => u.trim()).filter((u) => /^wss?:\/\//.test(u));
  return [...new Set(urls)];
}

function log(message: string, fields: Record<string, unknown> = {}): void {
  // Never log pubkeys, push tokens or event ids (design §14).
  console.log(JSON.stringify({ message, ...fields }));
}

function sameText(a: string, b: string): boolean {
  const enc = new TextEncoder();
  const [x, y] = [enc.encode(a), enc.encode(b)];
  return x.length === y.length && crypto.subtle.timingSafeEqual(x, y);
}


/**
 * The single watcher for every relay in RELAY_URLS (docs/push-notification-free-tier-design.md §17).
 * Holds the device registry, one shared relay connection and the FCM outbox.
 */
export class RelayWatcher extends DurableObject<Env> {
  /** Network access. Tests replace it with a fake. */
  fetcher: Fetcher = (input, init) => fetch(input, init);

  private readonly sql: SqlStorage;
  private readonly verifySignatures: boolean;
  /** One per relay in RELAY_URLS; each connects, rotates and recovers on its own. */
  private slots: RelaySlot[] = [];

  private devicesByPubkey = new Map<string, DeviceTarget[]>();
  private watchedKey = "";

  private cleanupAt = 0;
  private fcmBlockedUntil = 0;

  private recentIds = new Set<string>();
  private flushing = false;
  private fcm: FcmAuth | null | undefined;

  private counters: Record<string, number> = {};

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.verifySignatures = (env.VERIFY_SIGNATURES as string) !== "false";
    const urls = relayUrls(env);
    const watcher = this;
    const host: RelaySlotHost = {
      get fetcher() {
        return watcher.fetcher;
      },
      chunkSize: Math.max(1, Number(env.PUBKEYS_PER_FILTER) || 200),
      pubkeys: () => [...this.devicesByPubkey.keys()],
      onEvent: (raw, relayUrl) => this.onEvent(raw, relayUrl),
      saveCursor: (relayUrl, coveredUntil) =>
        this.sql.exec(
          `INSERT INTO relay_cursors (relay_url, covered_until, updated_at) VALUES (?, ?, ?)
           ON CONFLICT(relay_url) DO UPDATE SET covered_until = excluded.covered_until, updated_at = excluded.updated_at`,
          relayUrl, coveredUntil, Date.now(),
        ),
      reschedule: () => void this.scheduleAlarm(),
      count: (name) => this.count(name),
      log,
    };
    ctx.blockConcurrencyWhile(async () => {
      this.sql.exec(SCHEMA);
      const cursors = new Map(
        this.sql
          .exec<{ relay_url: string; covered_until: number }>("SELECT relay_url, covered_until FROM relay_cursors")
          .toArray()
          .map((row) => [row.relay_url, row.covered_until] as const),
      );
      this.slots = urls.map((url, i) => new RelaySlot(url, i, host, cursors.get(url) ?? 0));
      this.reloadDevices(false);
    });
  }

  // ---------------------------------------------------------------- RPC: API

  async register(auth: AuthProof, input: DeviceInput): Promise<ApiResult> {
    if (!this.consumeAuth(auth)) return { status: 401, body: { error: "replay" } };
    const existing = this.sql
      .exec<{ pubkey: string }>("SELECT pubkey FROM devices WHERE device_id = ?", input.deviceId)
      .toArray()[0];
    if (existing && existing.pubkey !== auth.pubkey) return { status: 409, body: { error: "device_owned_by_another_pubkey" } };
    if (!existing) {
      const count = this.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM devices WHERE pubkey = ?", auth.pubkey).one().n;
      if (count >= MAX_DEVICES_PER_PUBKEY) return { status: 409, body: { error: "too_many_devices" } };
    }
    const now = Date.now();
    const p = input.notifications;
    this.ctx.storage.transactionSync(() => {
      // Same account, same token, new device id: the app was reinstalled. Drop the stale row.
      this.sql.exec(
        `DELETE FROM delivery_outbox WHERE device_id IN
           (SELECT device_id FROM devices WHERE pubkey = ? AND push_token = ? AND device_id <> ?)`,
        auth.pubkey, input.pushToken, input.deviceId,
      );
      this.sql.exec(
        "DELETE FROM devices WHERE pubkey = ? AND push_token = ? AND device_id <> ?",
        auth.pubkey, input.pushToken, input.deviceId,
      );
      this.sql.exec(
        `INSERT INTO devices (device_id, pubkey, platform, push_token, locale,
           notify_mentions, notify_replies, notify_reactions, notify_reposts, enabled, created_at, updated_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
         ON CONFLICT(device_id) DO UPDATE SET
           platform = excluded.platform, push_token = excluded.push_token, locale = excluded.locale,
           notify_mentions = excluded.notify_mentions, notify_replies = excluded.notify_replies,
           notify_reactions = excluded.notify_reactions, notify_reposts = excluded.notify_reposts,
           enabled = 1, updated_at = excluded.updated_at, last_seen_at = excluded.last_seen_at`,
        input.deviceId, auth.pubkey, input.platform, input.pushToken, input.locale,
        +p.mentions, +p.replies, +p.reactions, +p.reposts, now, now, now,
      );
    });
    this.reloadDevices(true);
    return { status: existing ? 200 : 201, body: { deviceId: input.deviceId } };
  }

  async unregister(auth: DeviceAuth, deviceId: string): Promise<ApiResult> {
    const denied = this.authorize(auth, deviceId);
    if (denied) return denied;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM delivery_outbox WHERE device_id = ?", deviceId);
      this.sql.exec("DELETE FROM devices WHERE device_id = ?", deviceId);
    });
    this.reloadDevices(true);
    return { status: 200, body: { deviceId } };
  }

  async updatePreferences(auth: DeviceAuth, deviceId: string, patch: Partial<Preferences>): Promise<ApiResult> {
    const denied = this.authorize(auth, deviceId);
    if (denied) return denied;
    const sets: string[] = [];
    const values: number[] = [];
    for (const type of Object.keys(PREF_FOR_TYPE) as NotificationType[]) {
      const value = patch[PREF_FOR_TYPE[type]];
      if (value === undefined) continue;
      sets.push(`${PREF_COLUMN[type]} = ?`);
      values.push(+value);
    }
    this.sql.exec(`UPDATE devices SET ${sets.join(", ")}, updated_at = ? WHERE device_id = ?`, ...values, Date.now(), deviceId);
    this.reloadDevices(true);
    return { status: 200, body: { deviceId } };
  }

  /**
   * The FCM token changed. The old token is the proof, so the app can fix every account on the device
   * without their signers. Re-enables a device FCM had reported as unregistered.
   */
  async updateToken(auth: DeviceAuth, deviceId: string, pushToken: string): Promise<ApiResult> {
    const denied = this.authorize(auth, deviceId);
    if (denied) return denied;
    const { pubkey } = this.sql.exec<{ pubkey: string }>("SELECT pubkey FROM devices WHERE device_id = ?", deviceId).one();
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec(
        `DELETE FROM delivery_outbox WHERE device_id IN
           (SELECT device_id FROM devices WHERE pubkey = ? AND push_token = ? AND device_id <> ?)`,
        pubkey, pushToken, deviceId,
      );
      this.sql.exec("DELETE FROM devices WHERE pubkey = ? AND push_token = ? AND device_id <> ?", pubkey, pushToken, deviceId);
      this.sql.exec("UPDATE devices SET push_token = ?, enabled = 1, updated_at = ? WHERE device_id = ?", pushToken, now, deviceId);
    });
    this.reloadDevices(true);
    return { status: 200, body: { deviceId } };
  }

  // ---------------------------------------------------------- RPC: operations

  /** Called by the cron watchdog: connect if we should be connected, and keep an alarm pending. */
  async ensureRunning(): Promise<void> {
    const now = Date.now();
    for (const slot of this.slots) {
      if (slot.isIdle && this.devicesByPubkey.size > 0) slot.rotationAt = Math.min(slot.rotationAt, now);
      if (slot.rotationAt <= now) await slot.rotateOrConnect();
    }
    await this.scheduleAlarm();
  }

  async stats(): Promise<WatcherStats> {
    const outbox = this.sql
      .exec<{ n: number; next: number | null; oldest: number | null }>(
        "SELECT COUNT(*) AS n, MIN(next_attempt_at) AS next, MIN(created_at) AS oldest FROM delivery_outbox WHERE sent_at IS NULL",
      )
      .one();
    const devices = this.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM devices WHERE enabled = 1").one().n;
    return {
      connected: this.slots.some((slot) => slot.isConnected),
      relays: this.slots.map((slot) => slot.stats()),
      watchedPubkeys: this.devicesByPubkey.size,
      devices,
      outboxPending: outbox.n,
      nextOutboxAt: outbox.next,
      oldestPendingAt: outbox.oldest,
      counters: { ...this.counters },
    };
  }

  /** Forces a connection rotation after `delayMs` (tests and operations). */
  async rotateSoon(delayMs: number): Promise<void> {
    for (const slot of this.slots) slot.rotationAt = Date.now() + delayMs;
    await this.scheduleAlarm();
  }

  /** Drops the in-memory duplicate filter, as an eviction would (tests). */
  forgetRecentEvents(): void {
    this.recentIds.clear();
  }

  /** Runs the cleanup as if the clock read `now` (tests). */
  runCleanup(now: number): void {
    this.cleanup(now);
  }

  // ------------------------------------------------------------------- alarm

  override async alarm(): Promise<void> {
    try {
      const now = Date.now();
      // One relay at a time: each may open a connection, and the invocation's subrequests are limited.
      for (const slot of this.slots) if (now >= slot.rotationAt) await slot.rotateOrConnect();
      if (now >= this.cleanupAt) this.cleanup(now);
      for (const slot of this.slots) {
        slot.touchCoverage();
        slot.persistCursor(true);
      }
      await this.flushOutbox();
    } catch (e) {
      log("alarm failed", { error: String(e) });
    } finally {
      await this.scheduleAlarm();
    }
  }

  private async scheduleAlarm(): Promise<void> {
    const now = Date.now();
    if (this.cleanupAt === 0) this.cleanupAt = now + CLEANUP_INTERVAL_MS;
    // Only rows flushOutbox would actually pick up; otherwise a row it skips keeps the alarm firing.
    // While a flush is running it reschedules itself when done, so don't fire again meanwhile.
    const next = this.flushing
      ? null
      : this.sql
          .exec<{ next: number | null }>(
            `SELECT MIN(o.next_attempt_at) AS next
               FROM delivery_outbox o JOIN devices d ON d.device_id = o.device_id
              WHERE o.sent_at IS NULL AND d.enabled = 1`,
          )
          .one().next;
    const nextOutboxAt = next === null ? null : Math.max(next, this.fcmBlockedUntil);
    const rotationAt = Math.min(...this.slots.map((slot) => slot.rotationAt), now + CLEANUP_INTERVAL_MS);
    await this.ctx.storage.setAlarm(nextAlarmAt({ rotationAt, cleanupAt: this.cleanupAt, nextOutboxAt }, now));
  }

  // ------------------------------------------------------------------ events

  private onEvent(raw: unknown, relayUrl: string): void {
    if (!isEventShape(raw)) return;
    const event: NostrEvent = raw;
    if (this.recentIds.has(event.id)) return;
    this.count("events");
    const nowS = Math.floor(Date.now() / 1000);
    if (event.created_at > nowS + MAX_FUTURE_S || event.created_at < nowS - MAX_EVENT_AGE_S) return;
    if (!(WATCHED_KINDS as readonly number[]).includes(event.kind)) return;

    const targets = notificationTargets(event, (pk) => this.devicesByPubkey.has(pk));
    if (targets.length > 0 && this.verifySignatures && !verifyEvent(event)) {
      // Not remembered: a forged copy must not hide the genuine event.
      this.count("bad_signature");
      return;
    }
    this.remember(event.id);
    if (targets.length === 0) return;

    const now = Date.now();
    let inserted = 0;
    this.ctx.storage.transactionSync(() => {
      for (const { target, type } of targets) {
        // The relay it reached us through first: the app fetches the event from there.
        const payload: Delivery = { eventId: event.id, type, author: event.pubkey, target, relay: relayUrl };
        const json = JSON.stringify(payload);
        for (const device of this.devicesByPubkey.get(target) ?? []) {
          if (!device.prefs[PREF_FOR_TYPE[type]]) continue;
          inserted += this.sql.exec(
            `INSERT OR IGNORE INTO delivery_outbox (event_id, device_id, payload_json, attempts, next_attempt_at, created_at)
             VALUES (?, ?, ?, 0, ?, ?)`,
            event.id, device.deviceId, json, now, now,
          ).rowsWritten;
        }
      }
    });
    if (inserted > 0) {
      this.count("queued");
      void this.flushOutbox();
    }
  }

  private remember(id: string): void {
    this.recentIds.add(id);
    if (this.recentIds.size > RECENT_IDS_MAX) {
      // Sets iterate in insertion order: drop the oldest.
      const oldest = this.recentIds.values().next().value;
      if (oldest !== undefined) this.recentIds.delete(oldest);
    }
  }

  // ------------------------------------------------------------------ outbox

  private fcmAuth(): FcmAuth | null {
    if (this.fcm === undefined) {
      try {
        this.fcm = this.env.FCM_SERVICE_ACCOUNT ? new FcmAuth(parseServiceAccount(this.env.FCM_SERVICE_ACCOUNT), this.fetcher) : null;
      } catch (e) {
        log("FCM service account is invalid", { error: String(e) });
        this.fcm = null;
      }
      if (!this.fcm) log("FCM is not configured; notifications stay queued");
    }
    return this.fcm;
  }

  /** Sends one batch of due rows. More due rows are left to the next alarm (subrequest limit). */
  private async flushOutbox(): Promise<void> {
    if (this.flushing) return;
    const now = Date.now();
    if (now < this.fcmBlockedUntil) return;
    this.flushing = true;
    try {
      const rows = this.sql
        .exec<{ event_id: string; device_id: string; payload_json: string; attempts: number; push_token: string; locale: string }>(
          `SELECT o.event_id, o.device_id, o.payload_json, o.attempts, d.push_token, d.locale
             FROM delivery_outbox o JOIN devices d ON d.device_id = o.device_id
            WHERE o.sent_at IS NULL AND o.next_attempt_at <= ? AND d.enabled = 1
            ORDER BY o.next_attempt_at LIMIT ?`,
          now, SEND_BATCH,
        )
        .toArray();
      if (rows.length === 0) return;

      const fcm = this.fcmAuth();
      let token: string;
      try {
        if (!fcm) throw new Error("FCM is not configured");
        token = await fcm.accessToken();
      } catch (e) {
        log("FCM token unavailable", { error: String(e) });
        this.fcmBlockedUntil = Date.now() + FCM_UNAVAILABLE_BACKOFF_MS;
        return;
      }

      const send = async (row: (typeof rows)[number], accessToken: string): Promise<FcmOutcome> => {
        const body = JSON.stringify(buildFcmMessage(row.push_token, JSON.parse(row.payload_json) as Delivery, row.locale));
        try {
          const response = await this.fetcher(fcm.sendUrl, {
            method: "POST",
            headers: { authorization: `Bearer ${accessToken}`, "content-type": "application/json" },
            body,
          });
          const json = await response.json().catch(() => null);
          return fcmOutcome(response.status, json);
        } catch {
          return fcmOutcome(null, null);
        }
      };

      const outcomes = await Promise.all(rows.map((row) => send(row, token)));
      if (outcomes.includes("reauth")) {
        fcm.invalidate();
        try {
          const fresh = await fcm.accessToken();
          await Promise.all(
            rows.map(async (row, i) => {
              if (outcomes[i] === "reauth") {
                const again = await send(row, fresh);
                outcomes[i] = again === "reauth" ? "retry" : again;
              }
            }),
          );
        } catch {
          rows.forEach((_, i) => outcomes[i] === "reauth" && (outcomes[i] = "retry"));
        }
      }

      let devicesChanged = false;
      const doneAt = Date.now();
      this.ctx.storage.transactionSync(() => {
        rows.forEach((row, i) => {
          const outcome = outcomes[i]!;
          this.count(`fcm_${outcome}`);
          switch (outcome) {
            case "sent":
              this.sql.exec("UPDATE delivery_outbox SET sent_at = ? WHERE event_id = ? AND device_id = ?", doneAt, row.event_id, row.device_id);
              break;
            case "invalid_token":
              this.sql.exec(
                `DELETE FROM delivery_outbox WHERE sent_at IS NULL AND device_id IN
                   (SELECT device_id FROM devices WHERE push_token = ?)`,
                row.push_token,
              );
              this.sql.exec("UPDATE devices SET enabled = 0, updated_at = ? WHERE push_token = ?", doneAt, row.push_token);
              devicesChanged = true;
              break;
            case "retry": {
              const failures = row.attempts + 1;
              const delay = retryDelaySeconds(failures);
              if (delay === null) {
                this.sql.exec("DELETE FROM delivery_outbox WHERE event_id = ? AND device_id = ?", row.event_id, row.device_id);
              } else {
                this.sql.exec(
                  "UPDATE delivery_outbox SET attempts = ?, next_attempt_at = ? WHERE event_id = ? AND device_id = ?",
                  failures, doneAt + delay * SECOND, row.event_id, row.device_id,
                );
              }
              break;
            }
            default:
              this.sql.exec("DELETE FROM delivery_outbox WHERE event_id = ? AND device_id = ?", row.event_id, row.device_id);
          }
        });
      });
      if (devicesChanged) this.reloadDevices(true);
    } finally {
      this.flushing = false;
      // Anything still due (a full batch, rows queued while sending, a token backoff) goes to the next alarm.
      await this.scheduleAlarm();
    }
  }

  private cleanup(now: number): void {
    this.cleanupAt = now + CLEANUP_INTERVAL_MS;
    let devicesRemoved = 0;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM auth_dedup WHERE expires_at < ?", Math.floor(now / 1000));
      this.sql.exec("DELETE FROM delivery_outbox WHERE sent_at IS NOT NULL AND sent_at < ?", now - SENT_RETENTION_MS);
      this.sql.exec("DELETE FROM delivery_outbox WHERE sent_at IS NULL AND created_at < ?", now - UNSENT_MAX_AGE_MS);
      this.sql.exec(
        `DELETE FROM delivery_outbox WHERE device_id IN
           (SELECT device_id FROM devices WHERE (enabled = 0 AND updated_at < ?) OR last_seen_at < ?)`,
        now - DISABLED_DEVICE_RETENTION_MS, now - STALE_DEVICE_MS,
      );
      devicesRemoved = this.sql.exec(
        "DELETE FROM devices WHERE (enabled = 0 AND updated_at < ?) OR last_seen_at < ?",
        now - DISABLED_DEVICE_RETENTION_MS, now - STALE_DEVICE_MS,
      ).rowsWritten;
    });
    if (devicesRemoved > 0) this.reloadDevices(true);
  }

  // ----------------------------------------------------------------- helpers

  private consumeAuth(auth: AuthProof): boolean {
    return (
      this.sql.exec("INSERT OR IGNORE INTO auth_dedup (event_id, expires_at) VALUES (?, ?)", auth.eventId, auth.expiresAt)
        .rowsWritten > 0
    );
  }

  /** Null when `auth` may act on `deviceId`; otherwise the response to return. Unknown and foreign devices look the same. */
  private authorize(auth: DeviceAuth, deviceId: string): ApiResult | null {
    const notFound = { status: 404, body: { error: "not_found" } };
    const row = this.sql
      .exec<{ pubkey: string; push_token: string }>("SELECT pubkey, push_token FROM devices WHERE device_id = ?", deviceId)
      .toArray()[0];
    if (auth.kind === "nip98") {
      if (!this.consumeAuth(auth)) return { status: 401, body: { error: "replay" } };
      return row?.pubkey === auth.pubkey ? null : notFound;
    }
    return row && sameText(row.push_token, auth.pushToken) ? null : notFound;
  }

  /** Rebuilds the in-memory registry; when the watched pubkeys changed, resubscribes soon. */
  private reloadDevices(resubscribe: boolean): void {
    const rows = this.sql
      .exec<{ device_id: string; pubkey: string; m: number; r: number; x: number; p: number }>(
        `SELECT device_id, pubkey, notify_mentions AS m, notify_replies AS r, notify_reactions AS x, notify_reposts AS p
           FROM devices WHERE enabled = 1`,
      )
      .toArray();
    const map = new Map<string, DeviceTarget[]>();
    for (const row of rows) {
      const prefs = { mentions: !!row.m, replies: !!row.r, reactions: !!row.x, reposts: !!row.p };
      if (!prefs.mentions && !prefs.replies && !prefs.reactions && !prefs.reposts) continue;
      const list = map.get(row.pubkey) ?? [];
      list.push({ deviceId: row.device_id, prefs });
      map.set(row.pubkey, list);
    }
    this.devicesByPubkey = map;
    const key = [...map.keys()].sort().join(",");
    if (key === this.watchedKey) return;
    this.watchedKey = key;
    if (!resubscribe) return;
    for (const slot of this.slots) slot.resubscribeSoon(RESUBSCRIBE_DEBOUNCE_MS);
    void this.scheduleAlarm();
  }

  private count(name: string): void {
    this.counters[name] = (this.counters[name] ?? 0) + 1;
  }
}
