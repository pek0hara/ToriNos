import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { verifyEvent } from "./nostr";

/** How old an auth event may be (design: 5 minutes). */
export const NIP98_MAX_AGE_SECONDS = 300;
/** Allowed clock skew for events dated in the future. */
export const NIP98_MAX_FUTURE_SECONDS = 60;

export type Nip98Result =
  | { ok: true; pubkey: string; eventId: string; expiresAt: number }
  | { ok: false; reason: "missing" | "malformed" | "kind" | "time" | "url" | "method" | "payload" | "signature" };

export interface Nip98Request {
  url: string;
  method: string;
  body: Uint8Array | null;
}

function tagValue(tags: string[][], name: string): string | undefined {
  return tags.find((t) => t[0] === name)?.[1];
}

/**
 * Verifies `Authorization: Nostr <base64 kind 27235 event>`.
 * Replay protection is the caller's job: store `eventId` until `expiresAt`.
 */
export function verifyNip98(header: string | null, request: Nip98Request, now: number): Nip98Result {
  if (!header || !header.startsWith("Nostr ")) return { ok: false, reason: "missing" };
  let event: unknown;
  try {
    event = JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(header.slice(6).trim()), (c) => c.charCodeAt(0))));
  } catch {
    return { ok: false, reason: "malformed" };
  }
  if (typeof event !== "object" || event === null) return { ok: false, reason: "malformed" };
  const e = event as { kind?: unknown; created_at?: unknown; tags?: unknown };
  if (e.kind !== 27235) return { ok: false, reason: "kind" };
  if (!Array.isArray(e.tags) || typeof e.created_at !== "number") return { ok: false, reason: "malformed" };
  const tags = e.tags as string[][];

  if (e.created_at < now - NIP98_MAX_AGE_SECONDS || e.created_at > now + NIP98_MAX_FUTURE_SECONDS) {
    return { ok: false, reason: "time" };
  }
  if (tagValue(tags, "u") !== request.url) return { ok: false, reason: "url" };
  if (tagValue(tags, "method")?.toUpperCase() !== request.method.toUpperCase()) return { ok: false, reason: "method" };
  if (request.body && request.body.length > 0) {
    if (tagValue(tags, "payload")?.toLowerCase() !== bytesToHex(sha256(request.body))) return { ok: false, reason: "payload" };
  }
  if (!verifyEvent(event)) return { ok: false, reason: "signature" };

  return {
    ok: true,
    pubkey: event.pubkey,
    eventId: event.id,
    expiresAt: event.created_at + NIP98_MAX_AGE_SECONDS + NIP98_MAX_FUTURE_SECONDS,
  };
}
