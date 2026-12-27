package com.nostr.torinos.ui.components

import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.*


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.emoji.customEmojiMap
import com.nostr.torinos.ui.profile.AvatarCircle

@Composable
internal fun SensitiveContentWarning(
    onReveal: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "⚠️ 閲覧注意",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
        )
        TextButton(onClick = onReveal) {
            Text("内容を表示")
        }
    }
}

@Composable
internal fun QuotePreview(
    event: NostrEvent,
    profile: NostrProfile?,
    profiles: Map<String, NostrProfile>,
    onImageClick: (List<String>, Int) -> Unit,
    onNoteClick: ((eventId: String) -> Unit)? = null,
    showImagePreview: Boolean = true,
    /** 同じ引用が複数のカードに出ても再生状態を共有しないよう、引用元カードのIDを渡す。 */
    hostEventId: String = "",
) {
    val poll = remember(event) { event.pollDetails() }
    // 投票のポスト詳細は開けないので、カードを押しても移動しない。
    @Suppress("NAME_SHADOWING")
    val onNoteClick = onNoteClick.takeIf { poll == null }
    var sensitiveContentRevealed by remember(event.id) { mutableStateOf(false) }
    var imagePreviewRevealed by remember(event.id) { mutableStateOf(false) }
    val parsedContent = remember(event.content, event.tags, event.kind) {
        parseNoteContent(event)
    }
    val contentWarningPresent = remember(event.tags) {
        hasContentWarning(event.tags)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.small,
            )
            .clip(MaterialTheme.shapes.small)
            .then(
                if (onNoteClick != null) Modifier.clickable { onNoteClick(event.id) }
                else Modifier
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarCircle(
                pubkey = event.pubkey,
                name = profile?.bestName,
                pictureUrl = profile?.picture,
                size = 24,
                modifier = Modifier
                    .then(
                        if (onNoteClick != null) Modifier.clickable { onNoteClick(event.id) }
                        else Modifier
                    ),
            )
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    ProfileNameText(
                        profile = profile,
                        fallback = event.shortPubkey,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        // 投稿カードの名前と同じく、青はリンクに譲る。
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .then(
                                if (onNoteClick != null) Modifier.clickable { onNoteClick(event.id) }
                                else Modifier
                            ),
                    )
                }
                Text(
                    text = formatTimestamp(event.createdAt, todayTimeOnly = true),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (contentWarningPresent && !sensitiveContentRevealed) {
            SensitiveContentWarning(
                onReveal = { sensitiveContentRevealed = true },
            )
        } else {
            NoteTextAndImages(
                blocks = parsedContent.bodyBlocks,
                textStyle = MaterialTheme.typography.bodySmall,
                customEmojis = event.tags.customEmojiMap(),
                onProfileClick = { onNoteClick?.invoke(event.id) },
                profiles = profiles,
                onHashtagClick = null,
                showImages = showImagePreview || imagePreviewRevealed,
                onRevealImages = { imagePreviewRevealed = true },
                onImageClick = onImageClick,
                imageSpacing = 0.dp,
                singleImageMaxHeight = 180.dp,
                fillWidthWhenHeightCapped = true,
            )
            poll?.let { PollOptions(it) }
            parsedContent.playableMedia.forEach { media ->
                InlineMediaPlayer(
                    media = media,
                    sourceId = "$hostEventId>${event.id}",
                    showPoster = showImagePreview || imagePreviewRevealed,
                    maxHeight = 180.dp,
                )
            }
        }
    }
}

/** 投票の選択肢（見るだけ）。 */
@Composable
private fun PollOptions(poll: PollDetails) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        poll.options.forEach { option ->
            Text(
                text = option,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Text(
            text = listOfNotNull(
                "投票",
                "複数選択可".takeIf { poll.allowsMultiple },
                poll.endsAt?.let { "${formatTimestamp(it)} まで" },
            ).joinToString("・"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 本文の文章と画像を、書かれた順に並べる。文章の後に画像が続くだけの投稿は、これまでどおり文章の下に画像が1つのグリッドで出る。
 * 画像を隠す設定のときは、画像のまとまりごとに「画像 n枚」を出し、どれかを押すと全部を出す。
 */
@Composable
internal fun NoteTextAndImages(
    blocks: List<NoteBodyBlock>,
    textStyle: androidx.compose.ui.text.TextStyle,
    customEmojis: Map<String, String>,
    onProfileClick: (pubkey: String) -> Unit,
    profiles: Map<String, NostrProfile>,
    onHashtagClick: ((tag: String) -> Unit)?,
    showImages: Boolean,
    onRevealImages: () -> Unit,
    onImageClick: (List<String>, Int) -> Unit,
    /** 画像のまとまりの上に空ける間。親の Column が間を空けるときは 0。 */
    imageSpacing: androidx.compose.ui.unit.Dp,
    singleImageMaxHeight: androidx.compose.ui.unit.Dp = 400.dp,
    fillWidthWhenHeightCapped: Boolean = false,
) {
    // 拡大表示では、どのまとまりから開いても投稿の全画像をめくれるようにする。
    val allImageUrls = remember(blocks) {
        blocks.filterIsInstance<NoteBodyBlock.Images>().flatMap { block -> block.images.map { it.url } }
    }
    blocks.forEachIndexed { index, block ->
        when (block) {
            is NoteBodyBlock.Text -> {
                // 画像の下に続く文章は、画像との間を少し空ける。
                if (index > 0 && imageSpacing > 0.dp) Spacer(modifier = Modifier.height(imageSpacing))
                CollapsibleNoteText(
                    text = block.text,
                    style = textStyle,
                    customEmojis = customEmojis,
                    onProfileClick = onProfileClick,
                    profiles = profiles,
                    onHashtagClick = onHashtagClick,
                )
            }
            is NoteBodyBlock.Images -> {
                if (imageSpacing > 0.dp) Spacer(modifier = Modifier.height(imageSpacing))
                if (showImages) {
                    ImagePreviewGrid(
                        images = block.images,
                        singleImageMaxHeight = singleImageMaxHeight,
                        fillWidthWhenHeightCapped = fillWidthWhenHeightCapped,
                        onImageClick = { _, i -> onImageClick(allImageUrls, block.startIndex + i) },
                    )
                } else {
                    PreviewLoadPlaceholder(
                        label = "画像 ${block.images.size}枚",
                        onReveal = onRevealImages,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CollapsibleNoteText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    customEmojis: Map<String, String> = emptyMap(),
    onProfileClick: (pubkey: String) -> Unit,
    profiles: Map<String, NostrProfile>,
    onHashtagClick: ((tag: String) -> Unit)?,
) {
    var expanded by remember(text) { mutableStateOf(false) }
    var hasHiddenLines by remember(text) { mutableStateOf(false) }
    // 画像にするのはイベントのタグにある絵文字だけなので、1文字として数えるのもそれだけ。
    val customEmojiShortcodes = customEmojis.keys
    val hiddenRuns = remember(text) { findHiddenTextRuns(text) }
    var revealedHiddenTexts by remember(text) { mutableStateOf(emptySet<Int>()) }
    val toggleHiddenText: (Int) -> Unit = { index ->
        revealedHiddenTexts = if (index in revealedHiddenTexts) revealedHiddenTexts - index else revealedHiddenTexts + index
    }
    // 見えない隠し文字は、折りたたむかどうかの文字数に入れない。
    val collapsedTextLength = remember(text, customEmojiShortcodes, hiddenRuns) {
        countTextWithCustomEmojis(text, customEmojiShortcodes) - hiddenRuns.sumOf { it.end - it.start }
    }
    val exceedsCharacterLimit = collapsedTextLength > CollapsedTextCharacterLimit
    val displayedText = if (!expanded && exceedsCharacterLimit) {
        truncateTextPreservingWebUrlsAndCustomEmojis(
            text = text,
            maxLength = CollapsedTextCharacterLimit,
            customEmojiShortcodes = customEmojiShortcodes,
        )
    } else {
        text
    }
    val shouldShowToggle = expanded || exceedsCharacterLimit || hasHiddenLines

    LinkedText(
        text = displayedText,
        style = style,
        customEmojis = customEmojis,
        onProfileClick = onProfileClick,
        profiles = profiles,
        onHashtagClick = onHashtagClick,
        enableCustomEmojiLinks = true,
        hiddenTexts = HiddenTextReveal(revealedHiddenTexts, toggleHiddenText),
        maxLines = if (expanded) Int.MAX_VALUE else CollapsedTextMaxVisibleLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (!expanded) {
                hasHiddenLines = result.hasVisualOverflow
            }
        },
    )
    if (shouldShowToggle) {
        InlineTextAction(
            label = if (expanded) "閉じる" else "もっと見る",
            onClick = { expanded = !expanded },
        )
    }
    if (hiddenRuns.isNotEmpty()) {
        HiddenTextContent(text, revealedHiddenTexts, toggleHiddenText, customEmojis)
    }
}

internal const val CollapsedTextCharacterLimit = 140
internal const val CollapsedTextMaxVisibleLines = 9

/**
 * 本文の左端に揃えて置く、文字だけのボタン（「もっと見る」など）。
 * TextButton は左右の余白と最小幅 58dp を持ち、短い文字は中央に寄るため、本文の左端と揃わない。
 */
@Composable
internal fun InlineTextAction(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
    )
}
