export interface DueTimes {
  /** Next connection rotation (epoch ms). */
  rotationAt: number;
  /** Next cleanup run (epoch ms). */
  cleanupAt: number;
  /** Earliest pending outbox row, or null when there is none. */
  nextOutboxAt: number | null;
}

/** A Durable Object has a single alarm: set it to whatever is due first, never in the past. */
export function nextAlarmAt(due: DueTimes, now: number): number {
  const candidates = [due.rotationAt, due.cleanupAt];
  if (due.nextOutboxAt !== null) candidates.push(due.nextOutboxAt);
  return Math.max(now, Math.min(...candidates));
}
