import { describe, expect, it } from "vitest";
import { notificationTargets } from "../src/classify";
import { hexOf } from "./helpers";

const AUTHOR = hexOf("a");
const ME = hexOf("1");
const FRIEND = hexOf("2");
const STRANGER = hexOf("3");
const NOTE = hexOf("e");
const registered = new Set([ME, FRIEND]);
const isRegistered = (pk: string) => registered.has(pk);

function event(kind: number, tags: string[][], pubkey = AUTHOR) {
  return { id: hexOf("f"), pubkey, created_at: 1, kind, tags, content: "", sig: hexOf("0") + hexOf("0") };
}

describe("notificationTargets", () => {
  it("treats a kind 1 without e tags as a mention of every registered p", () => {
    const result = notificationTargets(event(1, [["p", ME], ["p", STRANGER], ["p", FRIEND]]), isRegistered);
    expect(result).toEqual([
      { target: ME, type: "mention" },
      { target: FRIEND, type: "mention" },
    ]);
  });

  it("treats a kind 1 with a reply or root e tag as a reply", () => {
    expect(notificationTargets(event(1, [["e", NOTE, "", "reply"], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "reply" }]);
    expect(notificationTargets(event(1, [["e", NOTE, "", "root"], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "reply" }]);
  });

  it("treats positional e tags (no marker) as a reply", () => {
    expect(notificationTargets(event(1, [["e", NOTE], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "reply" }]);
  });

  it("keeps a kind 1 that only quotes or mentions an event as a mention", () => {
    expect(notificationTargets(event(1, [["e", NOTE, "", "mention"], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "mention" }]);
    expect(notificationTargets(event(1, [["q", NOTE], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "mention" }]);
  });

  it("notifies only the last p of a reaction (the reacted event's author)", () => {
    const reaction = event(7, [["e", NOTE], ["p", FRIEND], ["p", ME]]);
    expect(notificationTargets(reaction, isRegistered)).toEqual([{ target: ME, type: "reaction" }]);
    const toStranger = event(7, [["e", NOTE], ["p", ME], ["p", STRANGER]]);
    expect(notificationTargets(toStranger, isRegistered)).toEqual([]);
  });

  it("notifies only the last p of a repost", () => {
    expect(notificationTargets(event(6, [["e", NOTE], ["p", ME]]), isRegistered)).toEqual([{ target: ME, type: "repost" }]);
  });

  it("never notifies the author about their own event", () => {
    expect(notificationTargets(event(1, [["p", ME]], ME), isRegistered)).toEqual([]);
    expect(notificationTargets(event(7, [["e", NOTE], ["p", ME]], ME), isRegistered)).toEqual([]);
  });

  it("lists each target once and ignores invalid p values and other kinds", () => {
    expect(notificationTargets(event(1, [["p", ME], ["p", ME], ["p", "zz"], ["p"]]), isRegistered)).toEqual([{ target: ME, type: "mention" }]);
    expect(notificationTargets(event(4, [["p", ME]]), isRegistered)).toEqual([]);
  });
});
