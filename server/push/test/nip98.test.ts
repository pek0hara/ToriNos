import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { describe, expect, it } from "vitest";
import { NIP98_MAX_AGE_SECONDS, verifyNip98 } from "../src/nip98";
import { newSigner, signEvent, type Signer } from "./helpers";

const URL_ = "https://push.example.com/v1/devices";
const NOW = 1_800_000_000;
const body = new TextEncoder().encode('{"deviceId":"d1"}');

function header(signer: Signer, overrides: { kind?: number; created_at?: number; tags?: string[][] } = {}): string {
  const tags = overrides.tags ?? [
    ["u", URL_],
    ["method", "POST"],
    ["payload", bytesToHex(sha256(body))],
  ];
  const event = signEvent(signer, { kind: overrides.kind ?? 27235, created_at: overrides.created_at ?? NOW, tags });
  return "Nostr " + btoa(JSON.stringify(event));
}

describe("verifyNip98", () => {
  const signer = newSigner();
  const request = { url: URL_, method: "POST", body };

  it("returns the signer's pubkey and when the replay record may be dropped", () => {
    const result = verifyNip98(header(signer), request, NOW);
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.pubkey).toBe(signer.pubkey);
      expect(result.eventId).toMatch(/^[0-9a-f]{64}$/);
      expect(result.expiresAt).toBeGreaterThanOrEqual(NOW + 60);
    }
  });

  it("requires the Nostr scheme and a decodable event", () => {
    expect(verifyNip98(null, request, NOW)).toEqual({ ok: false, reason: "missing" });
    expect(verifyNip98("Bearer abc", request, NOW)).toEqual({ ok: false, reason: "missing" });
    expect(verifyNip98("Nostr !!!", request, NOW)).toEqual({ ok: false, reason: "malformed" });
  });

  it("rejects a wrong kind, url, method or payload", () => {
    expect(verifyNip98(header(signer, { kind: 1 }), request, NOW)).toMatchObject({ ok: false, reason: "kind" });
    expect(verifyNip98(header(signer), { ...request, url: URL_ + "/other" }, NOW)).toMatchObject({ ok: false, reason: "url" });
    expect(verifyNip98(header(signer), { ...request, method: "DELETE" }, NOW)).toMatchObject({ ok: false, reason: "method" });
    const other = new TextEncoder().encode('{"deviceId":"d2"}');
    expect(verifyNip98(header(signer), { ...request, body: other }, NOW)).toMatchObject({ ok: false, reason: "payload" });
  });

  it("requires a payload tag whenever the request has a body", () => {
    const tags = [["u", URL_], ["method", "POST"]];
    expect(verifyNip98(header(signer, { tags }), request, NOW)).toMatchObject({ ok: false, reason: "payload" });
  });

  it("accepts a bodyless request without a payload tag", () => {
    const tags = [["u", URL_ + "/d1"], ["method", "DELETE"]];
    const result = verifyNip98(header(signer, { tags }), { url: URL_ + "/d1", method: "DELETE", body: null }, NOW);
    expect(result.ok).toBe(true);
  });

  it("only accepts events issued within the allowed window", () => {
    const old = header(signer, { created_at: NOW - NIP98_MAX_AGE_SECONDS - 1 });
    expect(verifyNip98(old, request, NOW)).toMatchObject({ ok: false, reason: "time" });
    const future = header(signer, { created_at: NOW + 61 });
    expect(verifyNip98(future, request, NOW)).toMatchObject({ ok: false, reason: "time" });
    expect(verifyNip98(header(signer, { created_at: NOW + 30 }), request, NOW).ok).toBe(true);
  });

  it("rejects a forged signature", () => {
    const event = JSON.parse(atob(header(signer).slice(6)));
    event.pubkey = newSigner().pubkey;
    expect(verifyNip98("Nostr " + btoa(JSON.stringify(event)), request, NOW)).toMatchObject({ ok: false, reason: "signature" });
  });
});
