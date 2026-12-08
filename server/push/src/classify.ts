import { isHex64, type NostrEvent } from "./nostr";

export type NotificationType = "mention" | "reply" | "reaction" | "repost";

export interface NotificationTarget {
  target: string;
  type: NotificationType;
}

/** Kinds the watcher subscribes to. */
export const WATCHED_KINDS = [1, 6, 7] as const;

function isReply(tags: string[][]): boolean {
  return tags.some((t) => t[0] === "e" && isHex64(t[1]) && t[3] !== "mention");
}

/**
 * Who should hear about `event`, among registered pubkeys.
 *
 * - kind 7 / 6: only the last `p` (NIP-25/18: the reacted/reposted event's author).
 *   Earlier `p` tags are thread participants who did not receive the reaction.
 * - kind 1: every `p`. A non-mention `e` tag makes it a reply; otherwise a mention.
 *
 * The author is never notified about their own event.
 */
export function notificationTargets(event: NostrEvent, isRegistered: (pubkey: string) => boolean): NotificationTarget[] {
  const ps = event.tags.filter((t) => t[0] === "p" && isHex64(t[1])).map((t) => t[1] as string);
  let candidates: string[];
  let type: NotificationType;
  switch (event.kind) {
    case 7:
      candidates = ps.slice(-1);
      type = "reaction";
      break;
    case 6:
      candidates = ps.slice(-1);
      type = "repost";
      break;
    case 1:
      candidates = ps;
      type = isReply(event.tags) ? "reply" : "mention";
      break;
    default:
      return [];
  }
  const seen = new Set<string>();
  const result: NotificationTarget[] = [];
  for (const pk of candidates) {
    if (pk === event.pubkey || seen.has(pk) || !isRegistered(pk)) continue;
    seen.add(pk);
    result.push({ target: pk, type });
  }
  return result;
}
