export type FcmOutcome = "sent" | "invalid_token" | "retry" | "reauth" | "drop";

interface FcmErrorBody {
  error?: { status?: string; message?: string; details?: Array<{ errorCode?: string }> };
}

/**
 * How to treat an FCM HTTP v1 response. `status` is null when the request itself failed.
 * https://firebase.google.com/docs/reference/fcm/rest/v1/ErrorCode
 */
export function fcmOutcome(status: number | null, body: unknown): FcmOutcome {
  if (status === null) return "retry";
  if (status >= 200 && status < 300) return "sent";
  if (status === 401) return "reauth";
  if (status === 429 || status >= 500) return "retry";

  const error = (body as FcmErrorBody | null)?.error;
  const codes = new Set((error?.details ?? []).map((d) => d.errorCode).filter(Boolean));
  if (codes.has("UNREGISTERED") || codes.has("SENDER_ID_MISMATCH")) return "invalid_token";
  if (status === 400 && /registration token/i.test(error?.message ?? "")) return "invalid_token";
  return "drop";
}

const RETRY_DELAYS = [30, 120, 600, 1800];

/** Seconds until the next try after `failures` failed attempts; null means give up. */
export function retryDelaySeconds(failures: number): number | null {
  return RETRY_DELAYS[failures - 1] ?? null;
}
