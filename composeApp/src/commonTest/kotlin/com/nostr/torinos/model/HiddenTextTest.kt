package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HiddenTextTest {
    @Test fun findsTheHiddenTextWhoseCarrierTheCursorTouches() {
        val hidden = encode("ひみつ")
        val text = "a🥟$hidden b"
        // 🥟 の前・後ろ・見えない文字の途中・末尾はどれも 🥟 をタップした位置。
        listOf(1, 3, 3 + 4, 3 + hidden.length).forEach { cursor ->
            assertEquals("ひみつ", draftHiddenTextAt(text, cursor)?.message, "cursor=$cursor")
        }
        assertNull(draftHiddenTextAt(text, 0))
        assertNull(draftHiddenTextAt(text, text.length))
    }

    @Test fun prefersTheCarrierAfterTheCursorWhenTwoTouch() {
        val text = "🥟" + encode("one") + "🍙" + encode("two")
        val secondCarrier = 2 + encode("one").length
        // 2つめの 🍙 の左半分をタップしたときは、1つめの終わりでなく 🍙 の方。
        assertEquals("two", draftHiddenTextAt(text, secondCarrier)?.message)
        assertEquals("one", draftHiddenTextAt(text, secondCarrier - 1)?.message)
    }

    @Test fun treatsACustomEmojiShortcodeAsTheWholeCarrier() {
        val text = "x:gyoza:" + encode("ひみつ")
        val run = draftHiddenTextAt(text, 2)
        assertEquals("ひみつ", run?.message)
        assertEquals(1, run?.carrierStart)
        assertNull(draftHiddenTextAt(text, 0))
    }

    @Test fun ignoresHiddenTextWithoutACarrier() {
        val text = " " + encode("ひみつ")
        assertNull(draftHiddenTextAt(text, 1))
    }

    @Test fun decodesFixedBytesFromTheSourceMapping() {
        // UTF-8 41 E3 81 82 = "Aあ"; each code point is E00F0 + byte.
        assertEquals(listOf("Aあ"), decodeHiddenTexts("🥟\uDB40\uDD31\uDB40\uDDD3\uDB40\uDD71\uDB40\uDD72"))
    }

    @Test fun decodesSourceFormatWithJapaneseEmojiAndNewlines() {
        assertEquals(listOf("秘密のメッセージ\n🥟\t次の行"), decodeHiddenTexts("本文🥟" + encode("秘密のメッセージ\n🥟\t次の行")))
    }

    @Test fun extractsMultipleRunsInOrderIncludingWithoutVisibleCarrier() {
        assertEquals(listOf("one", "two"), decodeHiddenTexts(encode("one") + " 🥟" + encode("two") + "本文"))
    }

    @Test fun preservesNestedContentForSeparateReveal() {
        val nested = "外側🥟" + encode("内側") + "末尾"
        val outer = decodeHiddenTexts("🥟" + encode(nested)).single()
        assertEquals(nested, outer)
        assertEquals(listOf("内側"), decodeHiddenTexts(outer))
    }

    @Test fun ignoresOrdinaryTextFlagsAndVariationSelectors() {
        assertTrue(decodeHiddenTexts("普通の投稿 🥟 ❤️ 👩‍💻 🇯🇵 🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC7F").isEmpty())
        assertTrue(decodeHiddenTexts("漢\uDB40\uDD00").isEmpty())
    }

    @Test fun ignoresInvalidUtf8AndUnpairedSurrogatesButContinuesScanning() {
        assertEquals(listOf("valid"), decodeHiddenTexts("\uDB40\uDDEF x" + encode("valid") + "\uDB40"))
        assertTrue(decodeHiddenTexts("\uDB40\uDC00\uDDEF").isEmpty())
    }

    @Test fun decodesNullAndFourByteUtf8() {
        val message = "\u0000\uD83F\uDFFF"
        assertEquals(listOf(message), decodeHiddenTexts(encode(message)))
    }

    @Test fun encoderMatchesTheSourceMappingAndRoundTrips() {
        val message = "秘密🥟\nA"
        assertEquals(encode(message), encodeHiddenText(message))
        assertEquals(listOf(message), decodeHiddenTexts("🥟" + encodeHiddenText(message)))
        assertEquals("", encodeHiddenText(""))
    }

    @Test fun findsTheEmojiRightBeforeEachRunAsItsCarrier() {
        val text = "あ🥟" + encode("one") + " 👍🏽" + encode("two") + " 👩‍💻" + encode("three") + "🇯🇵" + encode("four") + "❤️" + encode("five")
        val runs = findHiddenTextRuns(text)
        assertEquals(listOf("🥟", "👍🏽", "👩‍💻", "🇯🇵", "❤️"), runs.map { text.substring(it.carrierStart!!, it.start) })
        assertEquals(listOf("one", "two", "three", "four", "five"), runs.map { it.message })
    }

    @Test fun customEmojiCodeAndPlainLettersCarryTooButSpaceAndStartDoNot() {
        val text = ":bird:" + encode("a") + "x" + encode("b")
        assertEquals(listOf(":bird:".length - 1, ":bird:".length + 2 * 1), findHiddenTextRuns(text).map { it.carrierStart })
        assertNull(findHiddenTextRuns(encode("c")).single().carrierStart)
        assertNull(findHiddenTextRuns("本文 " + encode("d")).single().carrierStart)
        assertNull(findHiddenTextRuns("本文\n" + encode("e")).single().carrierStart)
    }

    private fun encode(text: String): String = buildString {
        text.encodeToByteArray().forEach { byte ->
            append('\uDB40')
            append((0xDCF0 + (byte.toInt() and 0xFF)).toChar())
        }
    }
}
