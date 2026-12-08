export interface Preferences {
  mentions: boolean;
  replies: boolean;
  reactions: boolean;
  reposts: boolean;
}

export interface DeviceInput {
  deviceId: string;
  platform: "ios" | "android";
  pushToken: string;
  locale: string;
  notifications: Preferences;
}

export type Parsed<T> = { ok: true; value: T } | { ok: false; error: string };

const PREFERENCE_KEYS = ["mentions", "replies", "reactions", "reposts"] as const;
const DEVICE_ID = /^[A-Za-z0-9-]{16,64}$/;
const LOCALE = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;

function isObject(v: unknown): v is Record<string, unknown> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

export function isDeviceId(v: unknown): v is string {
  return typeof v === "string" && DEVICE_ID.test(v);
}

export function parsePreferencesPatch(v: unknown): Parsed<Partial<Preferences>> {
  if (!isObject(v)) return { ok: false, error: "notifications must be an object" };
  const out: Partial<Preferences> = {};
  for (const [key, value] of Object.entries(v)) {
    if (!(PREFERENCE_KEYS as readonly string[]).includes(key)) return { ok: false, error: `unknown notification ${key}` };
    if (typeof value !== "boolean") return { ok: false, error: `${key} must be a boolean` };
    out[key as keyof Preferences] = value;
  }
  if (Object.keys(out).length === 0) return { ok: false, error: "no notification switches" };
  return { ok: true, value: out };
}

function isPushToken(v: unknown): v is string {
  return typeof v === "string" && v.length > 0 && v.length <= 4096;
}

export function parsePushTokenBody(v: unknown): Parsed<string> {
  if (!isObject(v) || !isPushToken(v.pushToken)) return { ok: false, error: "pushToken" };
  return { ok: true, value: v.pushToken };
}

export function parseDeviceInput(v: unknown): Parsed<DeviceInput> {
  if (!isObject(v)) return { ok: false, error: "body must be an object" };
  if (!isDeviceId(v.deviceId)) return { ok: false, error: "deviceId" };
  if (v.platform !== "ios" && v.platform !== "android") return { ok: false, error: "platform" };
  if (!isPushToken(v.pushToken)) return { ok: false, error: "pushToken" };
  const locale = v.locale ?? "ja-JP";
  if (typeof locale !== "string" || locale.length > 35 || !LOCALE.test(locale)) return { ok: false, error: "locale" };
  let notifications: Preferences = { mentions: true, replies: true, reactions: true, reposts: true };
  if (v.notifications !== undefined) {
    if (isObject(v.notifications) && Object.keys(v.notifications).length === 0) {
      // nothing to change
    } else {
      const patch = parsePreferencesPatch(v.notifications);
      if (!patch.ok) return patch;
      notifications = { ...notifications, ...patch.value };
    }
  }
  return { ok: true, value: { deviceId: v.deviceId, platform: v.platform, pushToken: v.pushToken, locale, notifications } };
}
