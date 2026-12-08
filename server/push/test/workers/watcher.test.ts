import { env, reset, runDurableObjectAlarm, runInDurableObject, SELF } from "cloudflare:test";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { WATCHER_NAME } from "../../src/names";
import type { RelayWatcher } from "../../src/watcher";
import { newSigner, signEvent, type Signer } from "../helpers";
import { FakeNetwork, RELAY_A, RELAY_B, sleep, waitFor } from "./fake-network";

const BASE = "https://push.test";
const stub = () => env.RELAY_WATCHER.get(env.RELAY_WATCHER.idFromName(WATCHER_NAME)) as DurableObjectStub<RelayWatcher>;
const nowS = () => Math.floor(Date.now() / 1000);

let authCounter = 0;
/**
 * Identical requests signed in the same second have the same event id (a replay). A counter tag keeps
 * every test request distinct; the server ignores tags it does not know.
 */
function auth(signer: Signer, method: string, url: string, body?: string): string {
  const createdAt = nowS();
  const tags = [["u", url], ["method", method], ["nonce", String(authCounter++)]];
  if (body) tags.push(["payload", bytesToHex(sha256(new TextEncoder().encode(body)))]);
  return "Nostr " + btoa(JSON.stringify(signEvent(signer, { kind: 27235, created_at: createdAt, tags })));
}

async function call(signer: Signer, method: string, path: string, json?: unknown, authorization?: string) {
  const body = json === undefined ? undefined : JSON.stringify(json);
  const url = BASE + path;
  return SELF.fetch(url, {
    method,
    headers: { authorization: authorization ?? auth(signer, method, url, body), "content-type": "application/json" },
    body,
  });
}

let deviceCounter = 0;
function device(overrides: Record<string, unknown> = {}) {
  deviceCounter++;
  return {
    deviceId: `0190a1b2-c3d4-7e5f-8a9b-${String(deviceCounter).padStart(12, "0")}`,
    platform: "android",
    pushToken: `token-${deviceCounter}`,
    locale: "ja-JP",
    ...overrides,
  };
}

let net: FakeNetwork;

// Each test starts with an empty registry and no relay connection.
afterEach(async () => {
  await reset();
});

beforeEach(async () => {
  net = new FakeNetwork((fn) => runInDurableObject(stub(), () => fn()));
  await runInDurableObject(stub(), (watcher: RelayWatcher) => {
    watcher.fetcher = net.fetcher;
  });
});

/** Registers a device and lets the watcher connect to both relays and catch up. */
async function registerAndConnect(signer: Signer, input = device()) {
  expect((await call(signer, "POST", "/v1/devices", input)).status).toBe(201);
  await runDurableObjectAlarm(stub());
  await waitFor(() => [RELAY_A, RELAY_B].every((r) => net.to(r).some((c) => net.reqs(c).length > 0)));
  await net.eose(net.latest(RELAY_A));
  await net.eose(net.latest(RELAY_B));
  return input;
}

const mentionOf = (from: Signer, to: Signer) => signEvent(from, { kind: 1, created_at: nowS(), tags: [["p", to.pubkey]] });

describe("API", () => {
  it("answers health checks", async () => {
    expect(await (await SELF.fetch(BASE + "/health")).json()).toEqual({ ok: true });
  });

  it("registers a device for the signer and refuses to replay the same auth event", async () => {
    const me = newSigner();
    const input = device();
    const body = JSON.stringify(input);
    const header = auth(me, "POST", BASE + "/v1/devices", body);
    expect((await call(me, "POST", "/v1/devices", input, header)).status).toBe(201);
    const replay = await call(me, "POST", "/v1/devices", input, header);
    expect(replay.status).toBe(401);
    expect(await replay.json()).toEqual({ error: "replay" });
    // A fresh auth event re-registers (token refresh).
    expect((await call(me, "POST", "/v1/devices", { ...input, pushToken: "new" })).status).toBe(200);
  });

  it("rejects requests without valid NIP-98 auth", async () => {
    const res = await SELF.fetch(BASE + "/v1/devices", { method: "POST", body: JSON.stringify(device()) });
    expect(res.status).toBe(401);
  });

  it("does not let another pubkey take over, delete or edit a device", async () => {
    const me = newSigner();
    const other = newSigner();
    const input = device();
    await call(me, "POST", "/v1/devices", input);
    expect((await call(other, "POST", "/v1/devices", input)).status).toBe(409);
    expect((await call(other, "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(404);
    expect((await call(other, "PATCH", `/v1/devices/${input.deviceId}/notifications`, { reactions: false })).status).toBe(404);
    expect((await call(me, "PATCH", `/v1/devices/${input.deviceId}/notifications`, { reactions: false })).status).toBe(200);
    expect((await call(me, "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(200);
    expect((await call(me, "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(404);
  });

  it("limits a pubkey to ten devices", async () => {
    const me = newSigner();
    for (let i = 0; i < 10; i++) expect((await call(me, "POST", "/v1/devices", device())).status).toBe(201);
    expect((await call(me, "POST", "/v1/devices", device())).status).toBe(409);
  });

  it("protects the stats endpoint with the admin token", async () => {
    expect((await SELF.fetch(BASE + "/v1/admin/stats")).status).toBe(401);
    const res = await SELF.fetch(BASE + "/v1/admin/stats", { headers: { authorization: "Bearer test-admin" } });
    expect(res.status).toBe(200);
    expect(await res.json()).toHaveProperty("watchedPubkeys");
  });
});

/** A request authenticated by the device's registered FCM token instead of NIP-98. */
async function callWithToken(pushToken: string, method: string, path: string, json?: unknown) {
  return SELF.fetch(BASE + path, {
    method,
    headers: { "x-push-token": pushToken, "content-type": "application/json" },
    body: json === undefined ? undefined : JSON.stringify(json),
  });
}

describe("push token auth", () => {
  it("lets the device unregister and change switches with its registered token", async () => {
    const me = newSigner();
    const input = device();
    await call(me, "POST", "/v1/devices", input);
    expect((await callWithToken("wrong", "PATCH", `/v1/devices/${input.deviceId}/notifications`, { reactions: false })).status).toBe(404);
    expect((await callWithToken(input.pushToken, "PATCH", `/v1/devices/${input.deviceId}/notifications`, { reactions: false })).status).toBe(200);
    expect((await callWithToken("wrong", "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(404);
    expect((await callWithToken(input.pushToken, "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(200);
    expect((await stub().stats()).devices).toBe(0);
  });

  it("does not accept a token for a different device id", async () => {
    const me = newSigner();
    const a = device();
    const b = device();
    await call(me, "POST", "/v1/devices", a);
    await call(me, "POST", "/v1/devices", b);
    expect((await callWithToken(a.pushToken, "DELETE", `/v1/devices/${b.deviceId}`)).status).toBe(404);
  });

  it("never registers a new device without NIP-98", async () => {
    const input = device();
    expect((await callWithToken(input.pushToken, "POST", "/v1/devices", input)).status).toBe(401);
  });

  it("requires some auth on device operations", async () => {
    const res = await SELF.fetch(BASE + "/v1/devices/0190a1b2-c3d4-7e5f-8a9b-000000000000", { method: "DELETE" });
    expect(res.status).toBe(401);
  });

  it("replaces the token with the old one as proof", async () => {
    const me = newSigner();
    const input = device();
    await call(me, "POST", "/v1/devices", input);
    const res = await callWithToken(input.pushToken, "PATCH", `/v1/devices/${input.deviceId}/token`, { pushToken: "rotated" });
    expect(res.status).toBe(200);
    // The old token no longer works; the new one does.
    expect((await callWithToken(input.pushToken, "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(404);
    expect((await callWithToken("rotated", "DELETE", `/v1/devices/${input.deviceId}`)).status).toBe(200);
  });

  it("rejects a malformed token body", async () => {
    const me = newSigner();
    const input = device();
    await call(me, "POST", "/v1/devices", input);
    expect((await callWithToken(input.pushToken, "PATCH", `/v1/devices/${input.deviceId}/token`, { pushToken: "" })).status).toBe(400);
  });
});

describe("relay to FCM", () => {
  it("subscribes on every relay and sends one FCM message per event and device", async () => {
    const me = newSigner();
    const friend = newSigner();
    const input = await registerAndConnect(me);

    for (const relay of [RELAY_A, RELAY_B]) {
      const [subId, filter] = net.reqs(net.latest(relay))[0]!;
      expect(subId.length).toBeLessThanOrEqual(50);
      expect(filter.kinds).toEqual([1, 6, 7]);
      expect(filter["#p"]).toContain(me.pubkey);
      expect(filter.since).toBeGreaterThan(nowS() - 200);
    }

    const reaction = signEvent(friend, { kind: 7, created_at: nowS(), tags: [["e", "e".repeat(64)], ["p", me.pubkey]], content: "+" });
    await net.events(net.latest(RELAY_A), reaction, reaction);
    await waitFor(() => net.fcmCalls.length > 0);
    await sleep(50);

    expect(net.fcmCalls).toHaveLength(1);
    expect(net.fcmCalls[0]!.token).toBe("token-1");
    expect(net.fcmCalls[0]!.body.message).toMatchObject({
      token: input.pushToken,
      notification: { body: "投稿にリアクションがありました" },
      data: { type: "reaction", eventId: reaction.id, author: friend.pubkey, target: me.pubkey, relay: RELAY_A },
    });
  });

  it("sends once when the same event arrives from several relays, naming the first one", async () => {
    const me = newSigner();
    const friend = newSigner();
    await registerAndConnect(me);
    const mention = mentionOf(friend, me);
    await net.events(net.latest(RELAY_B), mention);
    await net.events(net.latest(RELAY_A), mention);
    await waitFor(() => net.fcmCalls.length > 0);
    await sleep(50);
    expect(net.fcmCalls).toHaveLength(1);
    expect(net.fcmCalls[0]!.body.message.data.relay).toBe(RELAY_B);
  });

  it("keeps watching the other relays when one refuses to connect", async () => {
    net.refused.add(RELAY_B);
    const me = newSigner();
    const friend = newSigner();
    expect((await call(me, "POST", "/v1/devices", device())).status).toBe(201);
    await runDurableObjectAlarm(stub());
    await waitFor(() => net.to(RELAY_A).some((c) => net.reqs(c).length > 0));
    await net.eose(net.latest(RELAY_A));
    expect(net.to(RELAY_B)).toHaveLength(0);

    await net.events(net.latest(RELAY_A), mentionOf(friend, me));
    await waitFor(() => net.fcmCalls.length === 1);
    const stats = await stub().stats();
    expect(stats.relays.find((r) => r.url === RELAY_A)?.connected).toBe(true);
    expect(stats.relays.find((r) => r.url === RELAY_B)?.connected).toBe(false);
  });

  it("ignores forged events, the user's own events and switched-off types", async () => {
    const me = newSigner();
    const friend = newSigner();
    const input = await registerAndConnect(me);
    await call(me, "PATCH", `/v1/devices/${input.deviceId}/notifications`, { reposts: false });

    const forged = { ...mentionOf(friend, me), content: "changed" };
    const own = mentionOf(me, me);
    const repost = signEvent(friend, { kind: 6, created_at: nowS(), tags: [["e", "e".repeat(64)], ["p", me.pubkey]] });
    const mention = mentionOf(friend, me);
    await net.events(net.latest(RELAY_A), forged, own, repost, mention);

    await waitFor(() => net.fcmCalls.length > 0);
    await sleep(50);
    expect(net.fcmCalls.map((c) => c.body.message.data.eventId)).toEqual([mention.id]);
  });

  it("does not send again when a relay replays an event long after it was sent", async () => {
    const me = newSigner();
    const friend = newSigner();
    await registerAndConnect(me);
    const mention = mentionOf(friend, me);
    await net.events(net.latest(RELAY_A), mention);
    await waitFor(() => net.fcmCalls.length === 1);

    // A relay that was down comes back and replays the event 30 minutes later, after an eviction.
    await runInDurableObject(stub(), (watcher: RelayWatcher) => {
      watcher.forgetRecentEvents();
      watcher.runCleanup(Date.now() + 30 * 60 * 1000);
    });
    await net.events(net.latest(RELAY_B), mention);
    await sleep(100);
    expect(net.fcmCalls).toHaveLength(1);
  });

  it("forgets sent rows once no relay could still replay the event", async () => {
    const me = newSigner();
    const friend = newSigner();
    await registerAndConnect(me);
    await net.events(net.latest(RELAY_A), mentionOf(friend, me));
    await waitFor(() => net.fcmCalls.length === 1);
    const rows = () => runInDurableObject(stub(), (_w: RelayWatcher, state) =>
      state.storage.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM delivery_outbox").one().n);
    await runInDurableObject(stub(), (watcher: RelayWatcher) => watcher.runCleanup(Date.now() + 30 * 60 * 1000));
    expect(await rows()).toBe(1);
    await runInDurableObject(stub(), (watcher: RelayWatcher) => watcher.runCleanup(Date.now() + 71 * 60 * 1000));
    expect(await rows()).toBe(0);
  });

  it("disables a device whose token FCM no longer knows and stops watching its pubkey", async () => {
    const me = newSigner();
    const friend = newSigner();
    await registerAndConnect(me);
    net.fcmResponse = () =>
      Response.json({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 });
    await net.events(net.latest(RELAY_A), mentionOf(friend, me));
    await waitFor(() => net.fcmCalls.length === 1);
    await waitFor(async () => (await stub().stats()).watchedPubkeys === 0);
  });

  it("re-enables a device FCM had dropped once it sends its new token, and sends there", async () => {
    const me = newSigner();
    const friend = newSigner();
    const input = await registerAndConnect(me);
    net.fcmResponse = () =>
      Response.json({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 });
    await net.events(net.latest(RELAY_A), mentionOf(friend, me));
    await waitFor(async () => (await stub().stats()).watchedPubkeys === 0);

    net.fcmResponse = () => Response.json({ name: "ok" });
    const res = await callWithToken(input.pushToken, "PATCH", `/v1/devices/${input.deviceId}/token`, { pushToken: "rotated" });
    expect(res.status).toBe(200);
    expect((await stub().stats()).watchedPubkeys).toBe(1);

    // Whether the old connections are still open depends on the 2s resubscribe debounce; force fresh ones.
    const before = net.to(RELAY_A).length;
    await runInDurableObject(stub(), (watcher: RelayWatcher) => watcher.rotateSoon(0));
    const alarm = runDurableObjectAlarm(stub());
    await waitFor(() => net.to(RELAY_A).length > before && net.reqs(net.latest(RELAY_A)).length > 0);
    await net.eose(net.latest(RELAY_A));
    await waitFor(() => net.reqs(net.latest(RELAY_B)).length > 0);
    await net.eose(net.latest(RELAY_B));
    await alarm;
    const reply = signEvent(friend, { kind: 1, created_at: nowS(), tags: [["e", "e".repeat(64), "", "reply"], ["p", me.pubkey]] });
    await net.events(net.latest(RELAY_A), reply);
    await waitFor(() => net.fcmCalls.some((c) => c.body.message.data.eventId === reply.id));
    expect(net.fcmCalls.find((c) => c.body.message.data.eventId === reply.id)!.body.message.token).toBe("rotated");
  });

  it("retries a temporary FCM failure later instead of dropping it", async () => {
    const me = newSigner();
    const friend = newSigner();
    await registerAndConnect(me);
    net.fcmResponse = () => new Response("unavailable", { status: 503 });
    await net.events(net.latest(RELAY_A), mentionOf(friend, me));
    await waitFor(() => net.fcmCalls.length === 1);
    await waitFor(async () => (await stub().stats()).outboxPending === 1);
    const stats = await stub().stats();
    expect(stats.nextOutboxAt).toBeGreaterThan(Date.now() + 20_000);
  });

  it("rotates each relay to a new connection, closing the old one only after the new one caught up", async () => {
    const me = newSigner();
    await registerAndConnect(me);
    const oldA = net.latest(RELAY_A);
    const oldB = net.latest(RELAY_B);
    await runInDurableObject(stub(), (watcher: RelayWatcher) => watcher.rotateSoon(0));
    const alarm = runDurableObjectAlarm(stub());
    await waitFor(() => net.latest(RELAY_A) !== oldA && net.reqs(net.latest(RELAY_A)).length > 0);
    expect(net.closed(oldA)).toBe(false);

    // The old connection is still live, so the new one only needs a short overlap, not the 2-minute reconnect window.
    expect(net.reqs(net.latest(RELAY_A))[0]![1].since).toBeGreaterThanOrEqual(nowS() - 40);

    await net.eose(net.latest(RELAY_A));
    await waitFor(() => net.latest(RELAY_B) !== oldB && net.reqs(net.latest(RELAY_B)).length > 0);
    await net.eose(net.latest(RELAY_B));
    await alarm;
    await waitFor(() => net.closed(oldA) && net.closed(oldB));
  });
});
