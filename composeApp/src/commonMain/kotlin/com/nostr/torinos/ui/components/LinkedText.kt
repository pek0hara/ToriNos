package com.nostr.torinos.ui.components

import com.nostr.torinos.model.*

import com.nostr.torinos.emoji.CustomEmojiCodeRegex
import com.nostr.torinos.emoji.findStandaloneShortcodes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import com.nostr.torinos.model.NostrProfile
import kotlin.math.roundToInt

/**
 * 本文のリンク。招待（[com.nostr.torinos.chat.isInAppInviteLink]）はブラウザに渡さず、押したら参加シートで開く
 * （docs/buzz-invite-link-design.md 5.7）。それ以外は今までどおり OS に開かせる。
 */
fun inAppInviteOrUrlAnnotation(url: String, styles: TextLinkStyles): LinkAnnotation =
    if (com.nostr.torinos.chat.isInAppInviteLink(url)) {
        LinkAnnotation.Clickable(
            tag = "invite",
            styles = styles,
            linkInteractionListener = { com.nostr.torinos.chat.openInviteLinkInApp(url) },
        )
    } else {
        LinkAnnotation.Url(url = url, styles = styles)
    }

/** naddr のリンク（[TextLink.Address]）を開く。絵文字セットはアプリの画面、ほかは Web で開く。 */
fun openAddressLink(
    target: AddressLinkTarget,
    openCustomEmoji: (CustomEmojiOpenRequest) -> Unit,
    uriHandler: androidx.compose.ui.platform.UriHandler,
) {
    when (target) {
        is AddressLinkTarget.EmojiSet -> openCustomEmoji(CustomEmojiOpenRequest.of(shortcode = "", setAddress = target.address))
        is AddressLinkTarget.Web -> runCatching { uriHandler.openUri(target.url) }
    }
}

/**
 * 本文中のグループへのリンク（kind 39000 の naddr、`buzz://`）を開く処理。チャットタブを用意した画面だけが与える。
 * null の間は、これらのリンクを普通の文字として表示する。
 */
val LocalGroupLinkHandler = androidx.compose.runtime.compositionLocalOf<((String) -> Unit)?> { null }

/** テキスト内のURLをクリッカブルリンクにして表示する。登録済みカスタム絵文字(:shortcode:)はインライン画像に置換する */
@Composable
fun LinkedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    customEmojis: Map<String, String> = emptyMap(),
    onProfileClick: ((pubkey: String) -> Unit)? = null,
    profiles: Map<String, NostrProfile> = emptyMap(),
    onHashtagClick: ((tag: String) -> Unit)? = null,
    enableCustomEmojiLinks: Boolean = false,
    enableWebLinks: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    /** 渡すと、隠し文字の直前の絵文字をタップで開け閉めできるようにする。 */
    hiddenTexts: HiddenTextReveal? = null,
) {
    val openCustomEmoji = LocalCustomEmojiNavigator.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val toggleHiddenText by rememberUpdatedState(hiddenTexts?.onToggle)
    val hiddenTextsEnabled = hiddenTexts != null
    val hiddenRuns = remember(text, hiddenTextsEnabled) {
        if (hiddenTextsEnabled) findHiddenTextRuns(text) else emptyList()
    }
    val revealedHiddenTexts = hiddenTexts?.revealed.orEmpty()
    val hiddenCarrierBackground = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val revealedCarrierBackground = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    // NIP-30: 画像にするのはイベントの emoji タグにある絵文字だけ。閲覧者の登録絵文字は使わない（決定事項 D1）。
    val emojiMap = customEmojis
    val density = LocalDensity.current
    // インライン絵文字はテキストに合わせて1.2emで表示するため、デコード要求も同じ大きさに絞る。
    val emojiDecodeSizePx = remember(density, style.fontSize) {
        with(density) { (style.fontSize * 1.2f).toPx() }.roundToInt()
    }

    val linkColor = MaterialTheme.colorScheme.primary
    val linkStyle = TextLinkStyles(
        style = SpanStyle(
            color = linkColor,
            textDecoration = TextDecoration.Underline,
        ),
    )
    val includeProfiles = onProfileClick != null
    val includeHashtags = onHashtagClick != null
    val groupLinkHandler = LocalGroupLinkHandler.current
    val includeGroups = groupLinkHandler != null
    val links = remember(text, includeProfiles, includeHashtags, enableWebLinks, includeGroups) {
        findTextLinks(
            text,
            web = enableWebLinks,
            profiles = includeProfiles,
            groups = includeGroups,
            hashtags = includeHashtags,
            // 押すと Web で開くので、Web のリンクを出す表示でだけ短くする。
            addresses = enableWebLinks,
        )
    }

    val emojiSegments = remember(text, emojiMap, hiddenRuns) {
        if (emojiMap.isEmpty()) return@remember emptyList()
        CustomEmojiCodeRegex.findAll(text)
            .mapNotNull { match ->
                val shortcode = match.groupValues[1]
                val imageUrl = emojiMap[shortcode] ?: return@mapNotNull null
                val end = match.range.last + 1
                val hiddenIndex = hiddenRuns.indexOfFirst { it.start == end }.takeIf { it >= 0 }
                EmojiSegment(match.range.first, end, shortcode, imageUrl, hiddenIndex)
            }
            .toList()
    }
    // カスタム絵文字が運ぶものは画像側で扱うので、ここでは文字の絵文字が運ぶものだけ。
    val hiddenCarrierSegments = remember(hiddenRuns, emojiSegments) {
        hiddenRuns.mapIndexedNotNull { index, run ->
            val carrierStart = run.carrierStart ?: return@mapIndexedNotNull null
            if (emojiSegments.any { it.hiddenIndex == index }) return@mapIndexedNotNull null
            HiddenCarrierSegment(carrierStart, run.end, index)
        }
    }

    // 画像の分からないコードは、絵文字リンクを有効にした表示でだけ設定画面への検索リンクにする。
    val unregisteredEmojiSegments = remember(text, emojiMap, enableCustomEmojiLinks) {
        if (!enableCustomEmojiLinks) return@remember emptyList()
        findStandaloneShortcodes(text)
            .filter { match -> match.shortcode !in emojiMap }
            .map { match -> UnregisteredEmojiSegment(match.start, match.endExclusive, match.shortcode) }
    }

    val profileLabelKey = links.asSequence()
        .filterIsInstance<TextLink.Profile>()
        .joinToString(separator = "|") { link ->
            profiles[link.pubkey]?.bestName?.takeIf { it.isNotBlank() }.orEmpty()
        }
    val annotated = remember(
        text, links, emojiSegments, unregisteredEmojiSegments, hiddenCarrierSegments, revealedHiddenTexts,
        profileLabelKey, linkColor, onProfileClick, onHashtagClick, groupLinkHandler, openCustomEmoji, uriHandler,
    ) {
        buildAnnotatedString {
            val allSegments: List<Segment> = (
                links.map { Segment.Link(it) } +
                emojiSegments.map { Segment.Emoji(it) } +
                unregisteredEmojiSegments.map { Segment.UnregisteredEmoji(it) } +
                hiddenCarrierSegments.map { Segment.HiddenCarrier(it) }
            ).sortedBy { it.start }
            var cursor = 0
            for (segment in allSegments) {
                if (segment.start < cursor) continue
                if (segment.start > cursor) {
                    append(text.substring(cursor, segment.start))
                }
                when (segment) {
                    is Segment.Link -> when (val link = segment.link) {
                        is TextLink.Uri -> {
                            pushLink(inAppInviteOrUrlAnnotation(link.uri, linkStyle))
                            // 本文では短くして読めるようにする。開く先は元の URL のまま。
                            append(shortenUrlForDisplay(link.text))
                            pop()
                        }
                        is TextLink.Profile -> {
                            val label = profileLinkLabel(link.pubkey, profiles[link.pubkey]?.bestName)
                            pushLink(
                                LinkAnnotation.Clickable(
                                    tag = "npub:${link.pubkey}",
                                    styles = linkStyle,
                                    linkInteractionListener = { onProfileClick?.invoke(link.pubkey) },
                                ),
                            )
                            append(label)
                            pop()
                        }
                        is TextLink.Group -> {
                            pushLink(
                                LinkAnnotation.Clickable(
                                    tag = "group:${link.uri}",
                                    styles = linkStyle,
                                    linkInteractionListener = { groupLinkHandler?.invoke(link.uri) },
                                ),
                            )
                            append(groupLinkLabel(link.uri))
                            pop()
                        }
                        is TextLink.Address -> {
                            pushLink(
                                LinkAnnotation.Clickable(
                                    tag = "naddr:${link.naddr}",
                                    styles = linkStyle,
                                    linkInteractionListener = {
                                        openAddressLink(addressLinkTarget(link.naddr, link.reference), openCustomEmoji, uriHandler)
                                    },
                                ),
                            )
                            append(addressLinkLabel(link.kind))
                            pop()
                        }
                        is TextLink.Hashtag -> {
                            pushLink(
                                LinkAnnotation.Clickable(
                                    tag = "hashtag:${link.tag}",
                                    styles = linkStyle,
                                    linkInteractionListener = { onHashtagClick?.invoke(link.tag) },
                                ),
                            )
                            append(text.substring(link.start, link.endExclusive))
                            pop()
                        }
                    }
                    is Segment.Emoji -> appendInlineContent(
                        id = segment.data.inlineContentId,
                        alternateText = ":${segment.data.shortcode}:",
                    )
                    is Segment.HiddenCarrier -> {
                        val index = segment.data.hiddenIndex
                        pushLink(
                            LinkAnnotation.Clickable(
                                tag = "hidden-text:$index",
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        background = if (index in revealedHiddenTexts) revealedCarrierBackground else hiddenCarrierBackground,
                                    ),
                                ),
                                linkInteractionListener = { toggleHiddenText?.invoke(index) },
                            ),
                        )
                        append(text.substring(segment.start, segment.end))
                        pop()
                    }
                    is Segment.UnregisteredEmoji -> appendInlineContent(
                        id = unregisteredEmojiInlineContentId(segment.data.shortcode),
                        alternateText = ":${segment.data.shortcode}:",
                    )
                }
                cursor = segment.end
            }
            if (cursor < text.length) {
                append(text.substring(cursor))
            }
        }
    }

    // 横長の絵文字は、読み込めて縦横比が分かったら幅を広げる（ここで読むので、分かったときに描き直される）。
    val emojiRatios = emojiSegments.distinctBy { it.imageUrl }.associate { it.imageUrl to EmojiAspectRatios.of(it.imageUrl) }
    val inlineContent = remember(
        emojiRatios,
        emojiSegments,
        unregisteredEmojiSegments,
        linkColor,
        style,
        enableCustomEmojiLinks,
        emojiDecodeSizePx,
        revealedHiddenTexts,
    ) {
        buildMap {
            emojiSegments.distinctBy { it.inlineContentId }.forEach { emoji ->
                val hiddenIndex = emoji.hiddenIndex
                val ratio = emojiRatios[emoji.imageUrl] ?: 1f
                put(
                    emoji.inlineContentId,
                    InlineTextContent(
                        Placeholder(
                            width = (1.2f * ratio).em,
                            height = 1.2f.em,
                            placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
                        ),
                    ) {
                        NetworkImage(
                            url = emoji.imageUrl,
                            contentDescription = ":${emoji.shortcode}:",
                            contentScale = ContentScale.Fit,
                            // 横長なら幅に合わせて大きめに読む（正方形の枠で読むと高さが足りずぼやける）。
                            maxDecodeSizePx = (emojiDecodeSizePx * ratio).roundToInt(),
                            onSuccessSize = { size -> EmojiAspectRatios.record(emoji.imageUrl, size.width, size.height) },
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (hiddenIndex != null) {
                                        Modifier.background(
                                            if (hiddenIndex in revealedHiddenTexts) revealedCarrierBackground else hiddenCarrierBackground,
                                            RoundedCornerShape(4.dp),
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clipToBounds()
                                .then(
                                    // 隠し文字を運ぶ絵文字は、絵文字の画面ではなく隠し文字を開く。
                                    if (hiddenIndex != null) {
                                        Modifier.clickable { toggleHiddenText?.invoke(hiddenIndex) }
                                    } else if (enableCustomEmojiLinks) {
                                        Modifier.clickable {
                                            openCustomEmoji(CustomEmojiOpenRequest.of(emoji.shortcode, emoji.imageUrl))
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                    },
                )
            }
            unregisteredEmojiSegments.distinctBy { it.shortcode }.forEach { emoji ->
                val label = ":${emoji.shortcode}:"
                put(
                    unregisteredEmojiInlineContentId(emoji.shortcode),
                    InlineTextContent(
                        Placeholder(
                            width = (label.length * 0.58f).em,
                            height = 1.6f.em,
                            placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
                        ),
                    ) {
                        Text(
                            text = label,
                            style = style.copy(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                            ),
                            modifier = Modifier.clickable {
                                openCustomEmoji(CustomEmojiOpenRequest.of(emoji.shortcode))
                            },
                        )
                    },
                )
            }
        }
    }

    Text(
        text = annotated,
        modifier = modifier,
        style = style,
        color = color,
        inlineContent = inlineContent,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { result -> onTextLayout?.invoke(result) },
    )
}

@Composable
fun ProfileNameText(
    profile: NostrProfile?,
    fallback: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    LinkedText(
        text = profile?.bestName ?: fallback,
        modifier = modifier,
        style = if (fontWeight != null) style.copy(fontWeight = fontWeight) else style,
        color = color,
        customEmojis = profile?.customEmojis.orEmpty(),
        enableWebLinks = false,
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** 開いている隠し文字（本文の中での順番）と、開け閉めする処理。 */
class HiddenTextReveal(val revealed: Set<Int>, val onToggle: (Int) -> Unit)

private data class EmojiSegment(
    val start: Int,
    val end: Int,
    val shortcode: String,
    val imageUrl: String,
    /** すぐ後ろに隠し文字があるとき、その順番。 */
    val hiddenIndex: Int? = null,
) {
    val inlineContentId: String get() = if (hiddenIndex == null) ":$shortcode:" else ":$shortcode:#hidden$hiddenIndex"
}

private data class HiddenCarrierSegment(
    val start: Int,
    val end: Int,
    val hiddenIndex: Int,
)

private data class UnregisteredEmojiSegment(
    val start: Int,
    val end: Int,
    val shortcode: String,
)

private sealed class Segment {
    abstract val start: Int
    abstract val end: Int

    class Link(val link: TextLink) : Segment() {
        override val start get() = link.start
        override val end get() = link.endExclusive
    }
    class Emoji(val data: EmojiSegment) : Segment() {
        override val start get() = data.start
        override val end get() = data.end
    }
    class UnregisteredEmoji(val data: UnregisteredEmojiSegment) : Segment() {
        override val start get() = data.start
        override val end get() = data.end
    }
    class HiddenCarrier(val data: HiddenCarrierSegment) : Segment() {
        override val start get() = data.start
        override val end get() = data.end
    }
}

private fun unregisteredEmojiInlineContentId(shortcode: String): String = "unregistered-emoji:$shortcode"
