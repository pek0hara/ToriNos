import { schnorr } from "@noble/curves/secp256k1.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import type { NostrEvent } from "../src/nostr";

export interface Signer {
  secretKey: Uint8Array;
  pubkey: string;
}

export function newSigner(): Signer {
  const secretKey = schnorr.utils.randomSecretKey();
  return { secretKey, pubkey: bytesToHex(schnorr.getPublicKey(secretKey)) };
}

export function signEvent(
  signer: Signer,
  draft: { kind: number; created_at: number; tags?: string[][]; content?: string },
): NostrEvent {
  const tags = draft.tags ?? [];
  const content = draft.content ?? "";
  const serialized = JSON.stringify([0, signer.pubkey, draft.created_at, draft.kind, tags, content]);
  const idBytes = sha256(new TextEncoder().encode(serialized));
  return {
    id: bytesToHex(idBytes),
    pubkey: signer.pubkey,
    created_at: draft.created_at,
    kind: draft.kind,
    tags,
    content,
    sig: bytesToHex(schnorr.sign(idBytes, signer.secretKey)),
  };
}

export function hexOf(char: string): string {
  return char.repeat(64);
}
