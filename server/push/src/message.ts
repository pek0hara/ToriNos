import type { NotificationType } from "./classify";

export interface Delivery {
  eventId: string;
  type: NotificationType;
  author: string;
  target: string;
  relay: string;
}

const TEXTS: Record<"ja" | "en", Record<NotificationType, string>> = {
  ja: {
    mention: "メンションされました",
    reply: "新しい返信があります",
    reaction: "投稿にリアクションがありました",
    repost: "投稿がリポストされました",
  },
  en: {
    mention: "You were mentioned",
    reply: "You have a new reply",
    reaction: "Someone reacted to your post",
    repost: "Your post was reposted",
  },
};

/** Fixed text only: no post content, names or images leave the server (design §11). */
export function buildFcmMessage(token: string, delivery: Delivery, locale: string) {
  const lang = locale.toLowerCase().startsWith("ja") ? "ja" : "en";
  return {
    message: {
      token,
      notification: { title: "ToriNos", body: TEXTS[lang][delivery.type] },
      data: {
        type: delivery.type,
        eventId: delivery.eventId,
        author: delivery.author,
        target: delivery.target,
        relay: delivery.relay,
      },
      // The app creates one channel per type so people can mute, say, reactions in system settings.
      android: { collapse_key: delivery.eventId, notification: { channel_id: `push_${delivery.type}` } },
      // apns-collapse-id is limited to 64 bytes; a hex event id is exactly 64.
      apns: { headers: { "apns-collapse-id": delivery.eventId.slice(0, 64) } },
    },
  };
}
