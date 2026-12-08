import { describe, expect, it } from "vitest";
import { nextAlarmAt } from "../src/schedule";

describe("nextAlarmAt", () => {
  it("picks the earliest due time", () => {
    expect(nextAlarmAt({ rotationAt: 500, cleanupAt: 900, nextOutboxAt: 300 }, 100)).toBe(300);
    expect(nextAlarmAt({ rotationAt: 500, cleanupAt: 400, nextOutboxAt: null }, 100)).toBe(400);
  });

  it("never schedules in the past", () => {
    expect(nextAlarmAt({ rotationAt: 500, cleanupAt: 900, nextOutboxAt: 50 }, 100)).toBe(100);
  });
});
