package com.nostr.torinos.model

data class ParsedNoteContent(
    val textContent: String,
    val images: List<MediaMetadata>,
    val linkPreviewUrl: String?,
    /** 投稿カード内のプレイヤーで再生する動画・音声。本文での出現順。 */
    val playableMedia: List<MediaMetadata> = emptyList(),
    /** naddr で引用している記事。本文からは取り除き、記事カードで表示する。 */
    val articleQuotes: List<NostrAddressReference> = emptyList(),
    /**
     * 本文の順番どおりに並べた文章と画像。画像の間に文章を挟む投稿を、書かれた順に表示するために使う。
     * 続いた画像は1つの [NoteBodyBlock.Images] にまとめる。
     */
    val bodyBlocks: List<NoteBodyBlock> = emptyList(),
) {
    val imageUrls: List<String> get() = images.map { it.url }
}

sealed interface NoteBodyBlock {
    data class Text(val text: String) : NoteBodyBlock

    /** [startIndex] は全ブロックの画像を順に並べたときの先頭の位置。拡大表示で投稿の全画像をめくれるようにする。 */
    data class Images(val images: List<MediaMetadata>, val startIndex: Int) : NoteBodyBlock
}

fun parseNoteContent(event: NostrEvent): ParsedNoteContent {
    val content = event.content
    val inlineMetadata = parseImetaTags(event.tags)
        .filter { metadata -> content.contains(metadata.url) && metadata.mediaKind != null }
    val nip94Metadata = parseNip94Event(event)?.takeIf { it.mediaKind != null }
    val metadataByUrl = (inlineMetadata + listOfNotNull(nip94Metadata)).associateBy { it.url }
    val metadataFor = { url: String -> metadataByUrl[url] ?: MediaMetadata(url = url) }
    val imageUrls = (extractImageUrls(content) + metadataByUrl.filterValues { it.isImage }.keys)
        .distinct()
        .filter { url -> metadataFor(url).isImage }
    val images = imageUrls.map(metadataFor)
    val contentWithoutQuotes = stripNostrEventUris(content)
    val webUrls = extractWebUrls(contentWithoutQuotes)
    val playableMedia = (webUrls + metadataByUrl.keys)
        .distinct()
        .map(metadataFor)
        .filter { it.isPlayable }
    val hiddenUrls = imageUrls + playableMedia.map { it.url }
    val linkPreviewUrl = webUrls
        .firstOrNull { it !in hiddenUrls && !isImageUrl(it) && metadataFor(it).mediaKind == null }
    val textContent = if (hiddenUrls.isNotEmpty()) {
        hiddenUrls.fold(stripImageUrls(contentWithoutQuotes)) { text, url -> text.replace(url, "") }.trim()
    } else {
        contentWithoutQuotes
    }
    return ParsedNoteContent(
        textContent = textContent,
        images = images,
        linkPreviewUrl = linkPreviewUrl,
        playableMedia = playableMedia,
        articleQuotes = extractArticleQuoteReferences(content),
        bodyBlocks = if (images.isEmpty()) {
            listOfNotNull(textContent.takeIf { it.isNotBlank() }?.let(NoteBodyBlock::Text))
        } else {
            splitIntoBodyBlocks(contentWithoutQuotes, images, hiddenUrls)
        },
    )
}

/**
 * 本文を画像の位置で区切る。区切った文章は [ParsedNoteContent.textContent] と同じく画像・動画の URL を除いて前後を詰め、
 * 空になったものは捨てる。同じ画像が何度も書かれていれば最初の位置に出す。本文に URL が無い画像（NIP-94 など）は最後に置く。
 */
private fun splitIntoBodyBlocks(
    text: String,
    images: List<MediaMetadata>,
    hiddenUrls: List<String>,
): List<NoteBodyBlock> {
    // 長い URL から探し、短い URL が長い URL の一部に当たるのを避ける。
    val occurrences = mutableListOf<Pair<IntRange, Int>>()
    images.withIndex().sortedByDescending { it.value.url.length }.forEach { (imageIndex, media) ->
        var from = 0
        while (true) {
            val start = text.indexOf(media.url, from)
            if (start < 0) break
            val range = start until start + media.url.length
            if (occurrences.none { (taken, _) -> taken.first <= range.last && range.first <= taken.last }) {
                occurrences += range to imageIndex
            }
            from = start + media.url.length
        }
    }
    occurrences.sortBy { it.first.first }

    val cleanText = { chunk: String ->
        hiddenUrls.fold(stripImageUrls(chunk)) { acc, url -> acc.replace(url, "") }.trim()
    }
    val blocks = mutableListOf<NoteBodyBlock>()
    val placed = mutableSetOf<Int>()
    fun addImage(imageIndex: Int) {
        if (!placed.add(imageIndex)) return
        val last = blocks.lastOrNull()
        if (last is NoteBodyBlock.Images) {
            blocks[blocks.lastIndex] = last.copy(images = last.images + images[imageIndex])
        } else {
            blocks += NoteBodyBlock.Images(listOf(images[imageIndex]), startIndex = placed.size - 1)
        }
    }
    var cursor = 0
    occurrences.forEach { (range, imageIndex) ->
        cleanText(text.substring(cursor, range.first)).takeIf { it.isNotBlank() }?.let { blocks += NoteBodyBlock.Text(it) }
        addImage(imageIndex)
        cursor = range.last + 1
    }
    cleanText(text.substring(cursor)).takeIf { it.isNotBlank() }?.let { blocks += NoteBodyBlock.Text(it) }
    images.indices.forEach(::addImage)
    return blocks
}

internal fun hasContentWarning(tags: List<List<String>>): Boolean =
    tags.any { it.firstOrNull() == "content-warning" }

