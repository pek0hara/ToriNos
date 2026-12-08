import { describe, expect, it } from "vitest";
import { verifyEvent } from "../src/nostr";
import { newSigner, signEvent } from "./helpers";

describe("verifyEvent", () => {
  const signer = newSigner();

  it("accepts a correctly signed event", () => {
    const event = signEvent(signer, { kind: 1, created_at: 1_700_000_000, tags: [["p", signer.pubkey]], content: "こんにちは" });
    expect(verifyEvent(event)).toBe(true);
  });

  it("rejects an event whose content was changed after signing", () => {
    const event = signEvent(signer, { kind: 1, created_at: 1_700_000_000, content: "a" });
    expect(verifyEvent({ ...event, content: "b" })).toBe(false);
  });

  it("rejects an event whose id matches but the signature is someone else's", () => {
    const event = signEvent(signer, { kind: 1, created_at: 1_700_000_000 });
    const other = signEvent(newSigner(), { kind: 1, created_at: 1_700_000_000 });
    expect(verifyEvent({ ...event, sig: other.sig })).toBe(false);
  });

  it("rejects malformed shapes without throwing", () => {
    expect(verifyEvent(null)).toBe(false);
    expect(verifyEvent({})).toBe(false);
    expect(verifyEvent({ id: "x", pubkey: "y", created_at: 1, kind: 1, tags: [], content: "", sig: "z" })).toBe(false);
    const event = signEvent(signer, { kind: 1, created_at: 1_700_000_000 });
    expect(verifyEvent({ ...event, tags: [[1]] })).toBe(false);
    expect(verifyEvent({ ...event, created_at: 1.5 })).toBe(false);
  });
});
