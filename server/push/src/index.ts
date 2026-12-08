import { isDeviceId, parseDeviceInput, parsePreferencesPatch, parsePushTokenBody } from "./api";
import { WATCHER_NAME } from "./names";
import { verifyNip98 } from "./nip98";
import type { ApiResult, DeviceAuth, RelayWatcher } from "./watcher";

export { RelayWatcher } from "./watcher";

// Only handlers and entrypoint classes may be exported from the main module.
const MAX_BODY_BYTES = 8 * 1024;

function watcher(env: Env): DurableObjectStub<RelayWatcher> {
  return env.RELAY_WATCHER.get(env.RELAY_WATCHER.idFromName(WATCHER_NAME)) as DurableObjectStub<RelayWatcher>;
}

const json = (status: number, body: unknown) => Response.json(body, { status });
const reply = (result: ApiResult) => json(result.status, result.body);

async function readBody(request: Request): Promise<Uint8Array | null | "too_large"> {
  if (Number(request.headers.get("content-length") ?? 0) > MAX_BODY_BYTES) return "too_large";
  const bytes = new Uint8Array(await request.arrayBuffer());
  if (bytes.length > MAX_BODY_BYTES) return "too_large";
  return bytes.length > 0 ? bytes : null;
}

function parseJson(bytes: Uint8Array | null): unknown {
  if (!bytes) return undefined;
  try {
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    return undefined;
  }
}

async function isAdmin(request: Request, env: Env): Promise<boolean> {
  const expected = env.ADMIN_TOKEN;
  const given = request.headers.get("authorization")?.replace(/^Bearer /, "") ?? "";
  if (!expected) return false;
  const enc = new TextEncoder();
  const [a, b] = [enc.encode(given), enc.encode(expected)];
  return a.length === b.length && crypto.subtle.timingSafeEqual(a, b);
}

export default {
  async fetch(request, env): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === "GET" && path === "/health") return json(200, { ok: true });
    if (request.method === "GET" && path === "/v1/admin/stats") {
      if (!(await isAdmin(request, env))) return json(401, { error: "unauthorized" });
      return json(200, await watcher(env).stats());
    }

    const route =
      path === "/v1/devices" && request.method === "POST"
        ? { kind: "register" as const }
        : path.match(/^\/v1\/devices\/([^/]+)$/) && request.method === "DELETE"
          ? { kind: "unregister" as const, deviceId: decodeURIComponent(path.split("/")[3]!) }
          : path.match(/^\/v1\/devices\/([^/]+)\/notifications$/) && request.method === "PATCH"
            ? { kind: "preferences" as const, deviceId: decodeURIComponent(path.split("/")[3]!) }
            : path.match(/^\/v1\/devices\/([^/]+)\/token$/) && request.method === "PATCH"
              ? { kind: "token" as const, deviceId: decodeURIComponent(path.split("/")[3]!) }
              : null;
    if (!route) return json(404, { error: "not_found" });

    const body = await readBody(request);
    if (body === "too_large") return json(413, { error: "too_large" });
    // Binding a pubkey to a device (POST) always needs NIP-98. Operations on an existing device also accept
    // its registered FCM token, so the app can act for accounts whose signer it does not hold
    // (docs/push-notification-app-design.md §3).
    const authorization = request.headers.get("authorization");
    const pushToken = request.headers.get("x-push-token");
    let auth: DeviceAuth;
    if (authorization || route.kind === "register" || !pushToken) {
      const verified = verifyNip98(authorization, { url: request.url, method: request.method, body }, Math.floor(Date.now() / 1000));
      if (!verified.ok) return json(401, { error: verified.reason });
      auth = { kind: "nip98", pubkey: verified.pubkey, eventId: verified.eventId, expiresAt: verified.expiresAt };
    } else {
      auth = { kind: "push_token", pushToken };
    }

    switch (route.kind) {
      case "register": {
        const input = parseDeviceInput(parseJson(body));
        if (!input.ok) return json(400, { error: input.error });
        if (auth.kind !== "nip98") return json(401, { error: "missing" });
        return reply(await watcher(env).register(auth, input.value));
      }
      case "unregister":
        if (!isDeviceId(route.deviceId)) return json(404, { error: "not_found" });
        return reply(await watcher(env).unregister(auth, route.deviceId));
      case "preferences": {
        if (!isDeviceId(route.deviceId)) return json(404, { error: "not_found" });
        const patch = parsePreferencesPatch(parseJson(body));
        if (!patch.ok) return json(400, { error: patch.error });
        return reply(await watcher(env).updatePreferences(auth, route.deviceId, patch.value));
      }
      case "token": {
        if (!isDeviceId(route.deviceId)) return json(404, { error: "not_found" });
        const token = parsePushTokenBody(parseJson(body));
        if (!token.ok) return json(400, { error: token.error });
        return reply(await watcher(env).updateToken(auth, route.deviceId, token.value));
      }
    }
  },

  async scheduled(_controller, env, ctx): Promise<void> {
    ctx.waitUntil(watcher(env).ensureRunning());
  },
} satisfies ExportedHandler<Env>;
