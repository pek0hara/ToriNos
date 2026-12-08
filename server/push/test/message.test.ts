import { describe, expect, it } from "vitest";
import { buildFcmMessage } from "../src/message";
import { hexOf } from "./helpers";

const delivery = {
  eventId: hexOf("e"),
  type: "reaction" as const,
  author: hexOf("a"),
  target: hexOf("1"),
  relay: "wss://yabu.me/v2",
};

describe("buildFcmMessage", () => {
  it("uses fixed text and only ids in data", () => {
    const message = buildFcmMessage("tok", delivery, "ja-JP");
    expect(message).toEqual({
      message: {
        token: "tok",
        notification: { title: "ToriNos", body: "投稿にリアクションがありました" },
        data: { type: "reaction", eventId: hexOf("e"), author: hexOf("a"), target: hexOf("1"), relay: "wss://yabu.me/v2" },
        android: { collapse_key: hexOf("e"), notification: { channel_id: "push_reaction" } },
        apns: { headers: { "apns-collapse-id": hexOf("e") } },
      },
    });
  });

  it("puts each type in its own Android channel", () => {
    const channels = (["mention", "reply", "reaction", "repost"] as const).map(
      (type) => buildFcmMessage("tok", { ...delivery, type }, "ja").message.android.notification.channel_id,
    );
    expect(channels).toEqual(["push_mention", "push_reply", "push_reaction", "push_repost"]);
  });

  it("falls back to English for other locales", () => {
    expect(buildFcmMessage("tok", { ...delivery, type: "reply" }, "en-US").message.notification.body).toBe("You have a new reply");
    expect(buildFcmMessage("tok", { ...delivery, type: "mention" }, "fr").message.notification.body).toBe("You were mentioned");
  });
});
