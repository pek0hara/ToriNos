package com.nostr.torinos.ui.components

import com.nostr.torinos.model.NoteBodyBlock
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.parseNoteContent
import kotlin.test.Test
import kotlin.test.assertEquals

/** 本文の順番どおりに文章と画像を並べるための区切り（bodyBlocks）。 */
class ParsedNoteContentBlocksTest {
    private val a = "https://img.example/a.jpg"
    private val b = "https://img.example/b.png"
    private val c = "https://img.example/c.webp"

    @Test
    fun textAndImagesAlternateInContentOrder() {
        val parsed = parse("テストのための投稿\nジョビオくん\n$a\nジョビコちゃん\n$b")

        assertEquals(
            listOf(
                "T:テストのための投稿\nジョビオくん",
                "I:0:$a",
                "T:ジョビコちゃん",
                "I:1:$b",
            ),
            parsed.bodyBlocks.describe(),
        )
    }

    @Test
    fun textThenImagesStaysOneTextAndOneGrid() {
        val parsed = parse("見て\n$a\n$b")

        assertEquals(listOf("T:見て", "I:0:$a,$b"), parsed.bodyBlocks.describe())
    }

    @Test
    fun consecutiveImagesBetweenTextsShareOneGrid() {
        val parsed = parse("前\n$a $b\n後\n$c")

        assertEquals(
            listOf("T:前", "I:0:$a,$b", "T:後", "I:2:$c"),
            parsed.bodyBlocks.describe(),
        )
    }

    @Test
    fun imageFirstKeepsContentOrder() {
        val parsed = parse("$a\nこれは何でしょう")

        assertEquals(listOf("I:0:$a", "T:これは何でしょう"), parsed.bodyBlocks.describe())
    }

    @Test
    fun noImagesGivesTheWholeTextAsOneBlock() {
        val parsed = parse("ただの文章\n二行目")

        assertEquals(listOf("T:ただの文章\n二行目"), parsed.bodyBlocks.describe())
    }

    @Test
    fun repeatedImageUrlIsShownOnceAtItsFirstPlace() {
        val parsed = parse("$a\n間\n$a")

        assertEquals(listOf("I:0:$a", "T:間"), parsed.bodyBlocks.describe())
    }

    @Test
    fun mediaUrlsInsideATextBlockAreRemovedLikeTextContent() {
        val parsed = parse("前 https://media.example/clip.mp4\n$a\n後")

        assertEquals(listOf("T:前", "I:0:$a", "T:後"), parsed.bodyBlocks.describe())
    }

    @Test
    fun imetaImageWithoutExtensionIsPlacedWhereItsUrlIs() {
        val url = "https://blossom.example/0123abcd"
        val parsed = parse(
            content = "前\n$url\n後",
            tags = listOf(listOf("imeta", "url $url", "m image/jpeg")),
        )

        assertEquals(listOf("T:前", "I:0:$url", "T:後"), parsed.bodyBlocks.describe())
    }

    private fun List<NoteBodyBlock>.describe(): List<String> = map { block ->
        when (block) {
            is NoteBodyBlock.Text -> "T:${block.text}"
            is NoteBodyBlock.Images -> "I:${block.startIndex}:${block.images.joinToString(",") { it.url }}"
        }
    }

    private fun parse(content: String, tags: List<List<String>> = emptyList()) = parseNoteContent(
        NostrEvent(
            id = "id",
            pubkey = "pubkey",
            createdAt = 0,
            kind = 1,
            tags = tags,
            content = content,
            sig = "sig",
        ),
    )
}
