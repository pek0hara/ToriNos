import { WATCHED_KINDS } from "./classify";
import type { Fetcher } from "./fcm";

const SECOND = 1000;
const MINUTE = 60 * SECOND;

/** Outbound WebSockets keep a DO alive for at most 15 minutes, so rotate well before that. */
export const ROTATION_INTERVAL_MS = 8 * MINUTE;
/** Relays rotate at different times so one alarm never opens them all (subrequest limit). */
const ROTATION_STAGGER_MS = 40 * SECOND;
const IDLE_CHECK_INTERVAL_MS = 60 * MINUTE;
const EOSE_TIMEOUT_MS = 30 * SECOND;
const ROTATION_RETRY_MS = 1 * MINUTE;
const RECONNECT_BACKOFF_S = [5, 15, 30, 60, 120, 300];
const HEALTHY_RESET_MS = 5 * MINUTE;

/** After a gap (reconnect, restart), re-read this much before the last moment we know we covered. */
const RECONNECT_OVERLAP_S = 120;
/** While rotating, the old connection is still live, so a short overlap is enough. */
const ROTATION_OVERLAP_S = 30;
/** Notifications about older events are not worth sending (and are never re-read). */
export const MAX_EVENT_AGE_S = 3600;
const CURSOR_WRITE_INTERVAL_MS = 60 * SECOND;
const MAX_MESSAGE_BYTES = 128 * 1024;

export interface RelaySlotHost {
  readonly fetcher: Fetcher;
  readonly chunkSize: number;
  pubkeys(): string[];
  onEvent(raw: unknown, relayUrl: string): void;
  saveCursor(relayUrl: string, coveredUntil: number): void;
  /** Something about this slot's timing changed: recompute the alarm. */
  reschedule(): void;
  count(name: string): void;
  log(message: string, fields?: Record<string, unknown>): void;
}

interface RelayConnection {
  ws: WebSocket;
  generation: number;
  subIds: string[];
  waitingEose: Set<string>;
  caughtUp: Promise<void>;
  resolveCaughtUp: () => void;
  isCaughtUp: boolean;
  closed: boolean;
}

export interface RelaySlotStats {
  url: string;
  connected: boolean;
  coveredUntil: number;
  lastEventAt: number | null;
  lastEoseAt: number | null;
  failures: number;
}

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

/**
 * One relay's connection, cursor and reconnect backoff. Each relay fails and recovers on its own:
 * one relay being down never stops the others (docs/push-notification-free-tier-design.md §17).
 */
export class RelaySlot {
  /** Next connect / rotate / reconnect (epoch ms). */
  rotationAt = 0;

  private active: RelayConnection | null = null;
  private connecting = false;
  private generation = 0;
  private failures = 0;
  private healthySince: number | null = null;
  private cursorDirty = false;
  private cursorWrittenAt = 0;
  private lastEventAt: number | null = null;
  private lastEoseAt: number | null = null;

  constructor(
    readonly url: string,
    private readonly index: number,
    private readonly host: RelaySlotHost,
    /** Epoch seconds up to which this relay's events have all been seen. */
    private coveredUntil: number,
  ) {}

  get isConnected(): boolean {
    return this.active !== null && !this.active.closed;
  }

  get isIdle(): boolean {
    return !this.active && !this.connecting;
  }

  stats(): RelaySlotStats {
    return {
      url: this.url,
      connected: this.isConnected,
      coveredUntil: this.coveredUntil,
      lastEventAt: this.lastEventAt,
      lastEoseAt: this.lastEoseAt,
      failures: this.failures,
    };
  }

  /** The watched pubkeys changed: resubscribe soon (debounced), or right away if not connected. */
  resubscribeSoon(debounceMs: number): void {
    const now = Date.now();
    this.rotationAt = this.active || this.connecting ? Math.min(this.rotationAt, now + debounceMs) : now;
  }

  async rotateOrConnect(): Promise<void> {
    if (this.connecting) return;
    this.connecting = true;
    try {
      const pubkeys = this.host.pubkeys();
      if (pubkeys.length === 0) {
        // Nobody to watch: drop the connection so the DO can be evicted and stop costing duration.
        if (this.active) this.close(this.active);
        this.active = null;
        this.rotationAt = Date.now() + IDLE_CHECK_INTERVAL_MS;
        return;
      }
      const rotating = this.active !== null && !this.active.closed && this.active.isCaughtUp;
      const since = this.since(rotating);
      const conn = await this.open();
      this.subscribe(conn, pubkeys, since);

      if (!this.active) {
        this.active = conn;
        this.rotationAt = Date.now() + ROTATION_INTERVAL_MS + this.index * ROTATION_STAGGER_MS;
        void conn.caughtUp.then(() => this.markHealthy(conn));
        this.host.log("relay connected", { relay: this.url, pubkeys: pubkeys.length });
        return;
      }

      const caughtUp = await Promise.race([conn.caughtUp.then(() => true), sleep(EOSE_TIMEOUT_MS).then(() => false)]);
      if (!caughtUp || conn.closed) {
        this.host.log("rotation failed, keeping the old connection", { relay: this.url, caughtUp });
        this.close(conn);
        this.rotationAt = Date.now() + ROTATION_RETRY_MS;
        return;
      }
      const old = this.active;
      this.active = conn;
      this.markHealthy(conn);
      if (old) this.close(old);
      this.rotationAt = Date.now() + ROTATION_INTERVAL_MS;
    } catch (e) {
      this.host.log("relay connect failed", { relay: this.url, error: String(e) });
      if (!this.active) this.scheduleReconnect();
      else this.rotationAt = Date.now() + ROTATION_RETRY_MS;
    } finally {
      this.connecting = false;
    }
  }

  /** Writes the cursor if it moved, at most once a minute unless forced. */
  persistCursor(force: boolean): void {
    if (!this.cursorDirty) return;
    const now = Date.now();
    if (!force && now - this.cursorWrittenAt < CURSOR_WRITE_INTERVAL_MS) return;
    this.host.saveCursor(this.url, this.coveredUntil);
    this.cursorDirty = false;
    this.cursorWrittenAt = now;
  }

  /** While the active connection is caught up, everything up to now has been seen. */
  touchCoverage(): void {
    const conn = this.active;
    if (!conn || conn.closed || !conn.isCaughtUp) return;
    this.coveredUntil = Math.floor(Date.now() / 1000);
    this.cursorDirty = true;
    this.persistCursor(false);
  }

  private since(rotating: boolean): number {
    const nowS = Math.floor(Date.now() / 1000);
    if (rotating) return nowS - ROTATION_OVERLAP_S;
    const from = this.coveredUntil > 0 ? this.coveredUntil - RECONNECT_OVERLAP_S : nowS - RECONNECT_OVERLAP_S;
    return Math.max(from, nowS - MAX_EVENT_AGE_S);
  }

  private async open(): Promise<RelayConnection> {
    const response = await this.host.fetcher(this.url.replace(/^ws/, "http"), { headers: { Upgrade: "websocket" } });
    const ws = response.webSocket;
    if (!ws) throw new Error(`relay refused the upgrade: ${response.status}`);
    ws.accept();
    let resolveCaughtUp!: () => void;
    const caughtUp = new Promise<void>((resolve) => (resolveCaughtUp = resolve));
    const conn: RelayConnection = {
      ws,
      generation: ++this.generation,
      subIds: [],
      waitingEose: new Set(),
      caughtUp,
      resolveCaughtUp,
      isCaughtUp: false,
      closed: false,
    };
    ws.addEventListener("message", (e) => this.onMessage(conn, e.data));
    ws.addEventListener("close", () => this.onClosed(conn));
    ws.addEventListener("error", () => this.onClosed(conn));
    return conn;
  }

  private subscribe(conn: RelayConnection, pubkeys: string[], since: number): void {
    const size = this.host.chunkSize;
    for (let i = 0; i * size < pubkeys.length; i++) {
      const subId = `notify-g${conn.generation}-c${i}`;
      const filter = { kinds: [...WATCHED_KINDS], "#p": pubkeys.slice(i * size, (i + 1) * size), since };
      conn.subIds.push(subId);
      conn.waitingEose.add(subId);
      conn.ws.send(JSON.stringify(["REQ", subId, filter]));
    }
  }

  private close(conn: RelayConnection): void {
    if (conn.closed) return;
    conn.closed = true;
    try {
      for (const subId of conn.subIds) conn.ws.send(JSON.stringify(["CLOSE", subId]));
      conn.ws.close(1000, "rotate");
    } catch {
      // already gone
    }
  }

  private onClosed(conn: RelayConnection): void {
    const wasActive = conn === this.active;
    conn.closed = true;
    if (!wasActive) return;
    this.active = null;
    this.host.log("relay connection lost", { relay: this.url });
    this.scheduleReconnect();
    this.host.reschedule();
  }

  private scheduleReconnect(): void {
    if (this.healthySince !== null && Date.now() - this.healthySince >= HEALTHY_RESET_MS) this.failures = 0;
    this.healthySince = null;
    const base = RECONNECT_BACKOFF_S[Math.min(this.failures, RECONNECT_BACKOFF_S.length - 1)]!;
    this.failures++;
    this.rotationAt = Date.now() + base * SECOND * (1 + Math.random() * 0.2);
  }

  private markHealthy(conn: RelayConnection): void {
    if (conn !== this.active || conn.closed) return;
    this.healthySince ??= Date.now();
    this.touchCoverage();
  }

  private onMessage(conn: RelayConnection, data: string | ArrayBuffer): void {
    if (typeof data !== "string" || data.length > MAX_MESSAGE_BYTES) return;
    let message: unknown;
    try {
      message = JSON.parse(data);
    } catch {
      return;
    }
    if (!Array.isArray(message)) return;
    switch (message[0]) {
      case "EVENT":
        if (conn.subIds.includes(message[1])) {
          this.lastEventAt = Date.now();
          this.host.onEvent(message[2], this.url);
        }
        break;
      case "EOSE":
        conn.waitingEose.delete(message[1]);
        if (conn.waitingEose.size === 0 && !conn.isCaughtUp) {
          conn.isCaughtUp = true;
          this.lastEoseAt = Date.now();
          conn.resolveCaughtUp();
        }
        break;
      case "CLOSED":
        this.host.count("relay_closed_sub");
        this.host.log("relay closed a subscription", { relay: this.url, reason: String(message[2] ?? "").slice(0, 200) });
        if (conn === this.active) {
          this.close(conn);
          this.onClosed(conn);
        }
        break;
      case "NOTICE":
        this.host.log("relay notice", { relay: this.url, notice: String(message[1] ?? "").slice(0, 200) });
        break;
    }
    if (conn === this.active) this.touchCoverage();
  }
}
