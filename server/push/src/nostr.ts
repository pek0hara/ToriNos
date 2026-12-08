import { schnorr } from "@noble/curves/secp256k1.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";

export interface NostrEvent {
  id: string;
  pubkey: string;
  created_at: number;
  kind: number;
  tags: string[][];
  content: string;
  sig: string;
}

const HEX64 = /^[0-9a-f]{64}$/;
const HEX128 = /^[0-9a-f]{128}$/;

export function isHex64(value: unknown): value is string {
  return typeof value === "string" && HEX64.test(value);
}

/** Shape check only: fields present with the right types. */
export function isEventShape(value: unknown): value is NostrEvent {
  if (typeof value !== "object" || value === null) return false;
  const e = value as Record<string, unknown>;
  return (
    isHex64(e.id) &&
    isHex64(e.pubkey) &&
    typeof e.sig === "string" &&
    HEX128.test(e.sig) &&
    Number.isSafeInteger(e.created_at) &&
    Number.isSafeInteger(e.kind) &&
    typeof e.content === "string" &&
    Array.isArray(e.tags) &&
    e.tags.every((t) => Array.isArray(t) && t.every((v) => typeof v === "string"))
  );
}

export function computeEventId(e: Omit<NostrEvent, "id" | "sig">): string {
  const serialized = JSON.stringify([0, e.pubkey, e.created_at, e.kind, e.tags, e.content]);
  return bytesToHex(sha256(new TextEncoder().encode(serialized)));
}

/** Shape, id and Schnorr signature. Never throws. */
export function verifyEvent(value: unknown): value is NostrEvent {
  if (!isEventShape(value)) return false;
  if (computeEventId(value) !== value.id) return false;
  try {
    return schnorr.verify(hexToBytes(value.sig), hexToBytes(value.id), hexToBytes(value.pubkey));
  } catch {
    return false;
  }
}
