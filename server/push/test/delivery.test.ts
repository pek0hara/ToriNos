import { describe, expect, it } from "vitest";
import { fcmOutcome, retryDelaySeconds } from "../src/delivery";

function fcmError(status: string, errorCode?: string, message = "") {
  return {
    error: {
      status,
      message,
      details: errorCode ? [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode }] : [],
    },
  };
}

describe("fcmOutcome", () => {
  it("is sent on 200", () => {
    expect(fcmOutcome(200, { name: "projects/x/messages/1" })).toBe("sent");
  });

  it("disables the device when FCM says the token is gone or not ours", () => {
    expect(fcmOutcome(404, fcmError("NOT_FOUND", "UNREGISTERED"))).toBe("invalid_token");
    expect(fcmOutcome(403, fcmError("PERMISSION_DENIED", "SENDER_ID_MISMATCH"))).toBe("invalid_token");
    expect(fcmOutcome(400, fcmError("INVALID_ARGUMENT", "INVALID_ARGUMENT", "The registration token is not a valid FCM registration token"))).toBe("invalid_token");
  });

  it("drops (not disables) on an INVALID_ARGUMENT that is about the message", () => {
    expect(fcmOutcome(400, fcmError("INVALID_ARGUMENT", "INVALID_ARGUMENT", "Invalid value at 'message.data'"))).toBe("drop");
  });

  it("retries on 429, 5xx and network failures", () => {
    expect(fcmOutcome(429, fcmError("RESOURCE_EXHAUSTED", "QUOTA_EXCEEDED"))).toBe("retry");
    expect(fcmOutcome(500, null)).toBe("retry");
    expect(fcmOutcome(503, fcmError("UNAVAILABLE", "UNAVAILABLE"))).toBe("retry");
    expect(fcmOutcome(null, null)).toBe("retry");
  });

  it("asks for a new access token on 401", () => {
    expect(fcmOutcome(401, fcmError("UNAUTHENTICATED", "THIRD_PARTY_AUTH_ERROR"))).toBe("reauth");
  });

  it("drops other client errors", () => {
    expect(fcmOutcome(400, null)).toBe("drop");
    expect(fcmOutcome(413, null)).toBe("drop");
  });
});

describe("retryDelaySeconds", () => {
  it("backs off 30s, 2m, 10m, 30m and gives up on the fifth failure", () => {
    expect([1, 2, 3, 4, 5].map(retryDelaySeconds)).toEqual([30, 120, 600, 1800, null]);
  });
});
