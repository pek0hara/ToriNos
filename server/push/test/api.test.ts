import { describe, expect, it } from "vitest";
import { parseDeviceInput, parsePreferencesPatch, parsePushTokenBody } from "../src/api";

const valid = {
  deviceId: "0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b",
  platform: "android",
  pushToken: "fcm-token:APA91b",
  locale: "ja-JP",
};

describe("parseDeviceInput", () => {
  it("accepts a minimal registration and turns every notification on", () => {
    expect(parseDeviceInput(valid)).toEqual({
      ok: true,
      value: { ...valid, notifications: { mentions: true, replies: true, reactions: true, reposts: true } },
    });
  });

  it("keeps the given notification switches", () => {
    const result = parseDeviceInput({ ...valid, notifications: { reactions: false } });
    expect(result.ok && result.value.notifications).toEqual({ mentions: true, replies: true, reactions: false, reposts: true });
  });

  it("defaults the locale to ja-JP", () => {
    const { locale: _, ...rest } = valid;
    const result = parseDeviceInput(rest);
    expect(result.ok && result.value.locale).toBe("ja-JP");
  });

  it("rejects bad fields", () => {
    expect(parseDeviceInput(null).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, deviceId: "x" }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, deviceId: "a/b".repeat(10) }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, platform: "web" }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, pushToken: "" }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, pushToken: "t".repeat(4097) }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, locale: "ja JP" }).ok).toBe(false);
    expect(parseDeviceInput({ ...valid, notifications: { reactions: "no" } }).ok).toBe(false);
  });
});

describe("parsePreferencesPatch", () => {
  it("accepts any subset of the switches", () => {
    expect(parsePreferencesPatch({ reposts: false })).toEqual({ ok: true, value: { reposts: false } });
  });

  it("rejects an empty or unknown patch", () => {
    expect(parsePreferencesPatch({}).ok).toBe(false);
    expect(parsePreferencesPatch({ dms: true }).ok).toBe(false);
    expect(parsePreferencesPatch({ mentions: 1 }).ok).toBe(false);
  });
});

describe("parsePushTokenBody", () => {
  it("accepts a new token", () => {
    expect(parsePushTokenBody({ pushToken: "new-token" })).toEqual({ ok: true, value: "new-token" });
  });

  it("rejects a missing, empty or oversized token", () => {
    expect(parsePushTokenBody({}).ok).toBe(false);
    expect(parsePushTokenBody({ pushToken: "" }).ok).toBe(false);
    expect(parsePushTokenBody({ pushToken: "t".repeat(4097) }).ok).toBe(false);
    expect(parsePushTokenBody(null).ok).toBe(false);
  });
});
