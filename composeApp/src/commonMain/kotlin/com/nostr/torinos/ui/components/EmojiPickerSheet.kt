package com.nostr.torinos.ui.components

import com.nostr.torinos.emoji.PublishedEmojiSet
import com.nostr.torinos.emoji.EmojiSetAddress
import com.nostr.torinos.emoji.EmojiPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.draw.alpha
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.nostr.torinos.network.RelayStore
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.emoji.CustomEmoji
import com.nostr.torinos.emoji.EmojiSetDiscovery
import com.nostr.torinos.emoji.EmojiSetDiscoveryState
import com.nostr.torinos.emoji.normalizeEmojiSearchQuery

/** リアクション用に開いたピッカーで、デフォルトのリアクションを選べるようにするか。 */
internal enum class DefaultReactionPickerMode {
    /** タップで送る。上の「変更」から、デフォルトを選ぶ状態に切り替えられる。 */
    Offer,

    /** 設定画面から開く。最初からデフォルトを選ぶ状態で、選んだら閉じる。 */
    SelectOnly,
}

internal data class EmojiPickerSection(
    val title: String,
    val options: List<ReactionOption>,
)

/** ピッカー下部のボタンで選ぶ絞り込み。同時に1つだけ有効。 */
internal sealed interface EmojiPickerFilter {
    data object All : EmojiPickerFilter
    data object Favorites : EmojiPickerFilter
    data object Custom : EmojiPickerFilter
    /** グループのコミュニティの絵文字（Buzz）。 */
    data object Community : EmojiPickerFilter
    data class Category(val category: StandardEmojiCategory) : EmojiPickerFilter
}

/**
 * 表示するセクション。検索語（正規化済み）があれば絞り込みより優先して検索結果だけを出す。
 * 「すべて」は（グループなら）コミュニティ → お気に入り → 最近使った項目 → カスタム絵文字 → 標準カテゴリの順で、
 * 空のセクションは出さない。[isSendable] を満たさない項目はどこにも出さない（グループのリレーが拒否するもの）。
 */
internal fun emojiPickerSections(
    query: String,
    filter: EmojiPickerFilter,
    favorites: List<ReactionOption>,
    recent: List<ReactionOption>,
    custom: List<ReactionOption>,
    searchableCustom: List<ReactionOption.Custom>,
    community: EmojiPickerSection? = null,
    isSendable: (ReactionOption) -> Boolean = { true },
): List<EmojiPickerSection> =
    unfilteredEmojiPickerSections(query, filter, favorites, recent, custom, searchableCustom, community)
        .map { section -> section.copy(options = section.options.filter(isSendable)) }
        .let { sections ->
            if (query.isNotBlank() || filter != EmojiPickerFilter.All) {
                sections
            } else {
                val standardTitles = STANDARD_EMOJI_CATEGORIES.map { it.label }.toSet()
                sections.filter { it.options.isNotEmpty() || it.title in standardTitles }
            }
        }

private fun unfilteredEmojiPickerSections(
    query: String,
    filter: EmojiPickerFilter,
    favorites: List<ReactionOption>,
    recent: List<ReactionOption>,
    custom: List<ReactionOption>,
    searchableCustom: List<ReactionOption.Custom>,
    community: EmojiPickerSection?,
): List<EmojiPickerSection> {
    if (query.isNotBlank()) {
        val unicodeMatches = STANDARD_EMOJI_CATEGORIES.flatMap { category ->
            category.emojis.filter { emoji ->
                query in emoji ||
                    query in category.label.lowercase() ||
                    EMOJI_SEARCH_KEYWORDS[emoji].orEmpty().any { query in it }
            }
        }.distinct().map { ReactionOption.Unicode(it) }
        val communityMatches = community?.options.orEmpty()
            .filter { it is ReactionOption.Custom && query in it.shortcode.lowercase() }
        val customMatches = searchableCustom.filter { query in it.shortcode.lowercase() }
        return listOf(EmojiPickerSection("検索結果", (communityMatches + customMatches + unicodeMatches).distinctBy { it.key }))
    }
    return when (filter) {
        EmojiPickerFilter.Custom -> listOf(EmojiPickerSection("カスタム絵文字", custom))
        EmojiPickerFilter.Community -> listOfNotNull(community)
        EmojiPickerFilter.Favorites -> listOf(EmojiPickerSection("お気に入り", favorites))
        is EmojiPickerFilter.Category -> listOf(filter.category.toSection())
        EmojiPickerFilter.All -> listOfNotNull(
            community,
            EmojiPickerSection("お気に入り", favorites),
            EmojiPickerSection("最近使った項目", recent),
            EmojiPickerSection("カスタム絵文字", custom),
        ).filter { it.options.isNotEmpty() } + STANDARD_EMOJI_CATEGORIES.map { it.toSection() }
    }
}

private fun StandardEmojiCategory.toSection() = EmojiPickerSection(label, emojis.map { ReactionOption.Unicode(it) })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StandardEmojiPickerSheet(
    onDismiss: () -> Unit,
    onSelect: (ReactionOption) -> Unit,
    /** 絵文字セット画面を開く。投稿欄のように下書きを守ってから開く場合に渡す。省略するとシートを閉じて開く。 */
    onOpenCustomEmojiSettings: (() -> Unit)? = null,
    /**
     * 「絵文字セット」ボタンを出すか。入力欄から開くときは、下書きを守る [onOpenCustomEmojiSettings] を
     * 渡せる場合だけ出す。画面を移ると下書きが消える入力欄があるため。
     */
    showEmojiSetsButton: Boolean = true,
    /** リアクション用に開くときだけ渡す。投稿欄からは渡さない。 */
    defaultReactionMode: DefaultReactionPickerMode? = null,
    /** グループ（Buzz）で開くときのコミュニティの絵文字。フィードからは渡さない。 */
    community: CommunityEmojiPickerSource? = null,
    /** 送れる項目か。グループのリレーが拒否するものを出さない。フィードからは渡さない。 */
    isSendable: (ReactionOption) -> Boolean = { true },
    /**
     * 投稿欄から開くときだけ渡す。「ないしょ話」ボタン（🥟）を出す。ないしょ話の間は絵文字のタップで
     * 運ぶ絵文字（入力欄の左端）を切り替え、入力欄右の送信ボタンでその絵文字に文字を埋め込んで本文に入れる。
     * 入れられなかった（文字数の上限を超える）ときは false を返す。
     */
    onSelectWithHiddenText: ((ReactionOption, String) -> Boolean)? = null,
) {
    DismissKeyboardOnLeave()
    val accountSession = LocalAccountSession.current
    val openCustomEmoji = LocalCustomEmojiNavigator.current
    val openEmojiSets = onOpenCustomEmojiSettings ?: {
        onDismiss()
        openCustomEmoji(CustomEmojiOpenRequest.of(""))
    }
    val emojiPreferences = rememberEmojiPreferences()
    val savedCustomEmojis = remember(emojiPreferences.available) {
        emojiPreferences.available.sortedBy { it.shortcode.lowercase() }
    }
    val recentReactions = emojiPreferences.recent
    val favoriteEmojis = emojiPreferences.favorites
    val discoverySnapshot by EmojiSetDiscovery.state.collectAsState()
    val selectedRelay by RelayStore.selectedEmojiRelayUrl.collectAsState()
    val relaysLoaded by RelayStore.isLoaded.collectAsState()
    val discoveryState = discoverySnapshot.takeIf { it.relayUrl == selectedRelay }
        ?: EmojiSetDiscoveryState(relayUrl = selectedRelay)
    DisposableEffect(selectedRelay, relaysLoaded) {
        val release = if (relaysLoaded) selectedRelay?.let(EmojiSetDiscovery::acquire) else null
        onDispose { release?.invoke() }
    }
    val currentDefault = remember(emojiPreferences) { emojiPreferences.defaultReactionOption() }
    var selectingDefault by remember { mutableStateOf(defaultReactionMode == DefaultReactionPickerMode.SelectOnly) }
    val dismissKeyboard = rememberDismissKeyboard()
    var hiddenTextMode by remember { mutableStateOf(false) }
    var hiddenText by remember { mutableStateOf("") }
    var hiddenTextTooLong by remember { mutableStateOf(false) }
    // ないしょ話を運ぶ絵文字。Nostr では 🥟 に隠すのが慣例なので最初は 🥟。
    var hiddenTextCarrier by remember { mutableStateOf<ReactionOption>(ReactionOption.Unicode(HIDDEN_TEXT_DEFAULT_CARRIER)) }
    val sendHiddenText: () -> Unit = {
        if (hiddenText.isNotBlank() && onSelectWithHiddenText != null) {
            hiddenTextTooLong = !onSelectWithHiddenText(hiddenTextCarrier, hiddenText)
        }
    }
    val onTileClick: (ReactionOption?) -> Unit = { option ->
        if (selectingDefault) {
            accountSession.setDefaultReaction(option)
            if (defaultReactionMode == DefaultReactionPickerMode.SelectOnly) onDismiss() else selectingDefault = false
        } else if (option != null) {
            if (hiddenTextMode && onSelectWithHiddenText != null) {
                hiddenTextCarrier = option
                hiddenTextTooLong = false
            } else {
                onSelect(option)
            }
        }
    }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<EmojiPickerFilter>(EmojiPickerFilter.All) }
    fun select(next: EmojiPickerFilter) {
        query = ""
        filter = next
    }
    val normalizedQuery = normalizeEmojiSearchQuery(query)
    val customOptions = remember(emojiPreferences, savedCustomEmojis) {
        savedCustomEmojis.map { emojiPreferences.toReactionOption(it) }
    }
    val searchableCustomOptions = remember(emojiPreferences, savedCustomEmojis, discoveryState.publishedSets) {
        customEmojiSearchOptions(
            registered = savedCustomEmojis,
            published = discoveryState.publishedSets,
            setAddressOf = emojiPreferences::setAddressOf,
        )
    }
    val recentOptions = remember(emojiPreferences, recentReactions) {
        recentReactions
            .map { it.toReactionOption(emojiPreferences::setAddressOf) }
            .distinctBy { it.key }
            .take(24)
    }
    // カスタム（kind 10030 の順）のあとに、端末だけの Unicode のお気に入り（追加した順）を並べる（E6）。
    val favoriteOptions = remember(emojiPreferences, favoriteEmojis) {
        favoriteEmojis.map { emojiPreferences.toReactionOption(it) } +
            emojiPreferences.unicodeFavorites.map { ReactionOption.Unicode(it) }
    }
    val haptic = LocalHapticFeedback.current
    var favoriteNotice by remember { mutableStateOf<FavoriteNotice?>(null) }
    LaunchedEffect(favoriteNotice) {
        if (favoriteNotice != null) {
            delay(FAVORITE_NOTICE_MILLIS)
            favoriteNotice = null
        }
    }
    // 絵文字の長押しでお気に入りを付け外しする（E4）。デフォルトを選んでいる間はしない（E7）。
    val toggleFavorite: ((ReactionOption) -> Unit)? = accountSession?.customEmojis?.let { repository ->
        { option ->
            val wasFavorite = when (option) {
                is ReactionOption.Custom -> {
                    val emoji = CustomEmoji(option.shortcode, option.imageUrl)
                    emojiPreferences.isFavorite(emoji).also { repository.toggleFavorite(emoji) }
                }
                is ReactionOption.Unicode -> emojiPreferences.isUnicodeFavorite(option.value)
                    .also { repository.toggleUnicodeFavorite(option.value) }
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            favoriteNotice = FavoriteNotice(if (wasFavorite) "お気に入りから外しました" else "お気に入りに追加しました")
        }
    }
    val communitySection = remember(community?.emojis) {
        community?.let { source ->
            EmojiPickerSection(COMMUNITY_SECTION_TITLE, source.emojis.map { ReactionOption.Custom(it.shortcode, it.imageUrl) })
        }
    }
    val visibleSections = remember(
        normalizedQuery, filter, customOptions, favoriteOptions, recentOptions, searchableCustomOptions, communitySection, isSendable,
    ) {
        emojiPickerSections(
            query = normalizedQuery,
            filter = filter,
            favorites = favoriteOptions,
            recent = recentOptions,
            custom = customOptions,
            searchableCustom = searchableCustomOptions,
            community = communitySection,
            isSendable = isSendable,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        // 半分の高さで開いたとき、画面の下からはみ出している高さ。カテゴリ列をその分持ち上げる（E2）。
        var hiddenPx by remember { mutableIntStateOf(0) }
        var footerHeightPx by remember { mutableIntStateOf(0) }
        val density = LocalDensity.current
        val navigationBarBottom = WindowInsets.navigationBars.getBottom(density)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .onGloballyPositioned { coordinates ->
                    val rootHeight = coordinates.findRootCoordinates().size.height
                    val bottom = coordinates.positionInRoot().y + coordinates.size.height
                    hiddenPx = (bottom - (rootHeight - navigationBarBottom)).roundToInt().coerceAtLeast(0)
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                if (defaultReactionMode != null && accountSession != null) {
                    DefaultReactionHeader(
                        current = currentDefault,
                        selecting = selectingDefault,
                        onStartSelecting = { selectingDefault = true },
                        onCancel = {
                            if (defaultReactionMode == DefaultReactionPickerMode.SelectOnly) onDismiss() else selectingDefault = false
                        },
                        emojiSetsButton = if (showEmojiSetsButton) {
                            { EmojiSetsButton(onClick = openEmojiSets) }
                        } else {
                            null
                        },
                    )
                } else if (showEmojiSetsButton || onSelectWithHiddenText != null) {
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onSelectWithHiddenText != null) {
                            HiddenTextButton(
                                active = hiddenTextMode,
                                onClick = { hiddenTextMode = !hiddenTextMode },
                            )
                        }
                        if (showEmojiSetsButton) EmojiSetsButton(onClick = openEmojiSets)
                    }
                }
                if (hiddenTextMode && onSelectWithHiddenText != null) {
                    OutlinedTextField(
                        value = hiddenText,
                        onValueChange = {
                            hiddenText = it
                            hiddenTextTooLong = false
                        },
                        modifier = Modifier.fillMaxWidth().avoidStaleAccessibilityFocus(),
                        placeholder = { Text("ないしょの話") },
                        // 左端は運ぶ絵文字。下の一覧で絵文字をタップすると切り替わる。
                        leadingIcon = {
                            Box(
                                modifier = Modifier.semantics {
                                    contentDescription = "運ぶ絵文字 ${hiddenTextCarrier.defaultReactionLabel()}"
                                },
                            ) {
                                ReactionOptionIcon(hiddenTextCarrier, emojiSize = 22.sp, imageSize = 24.dp)
                            }
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = sendHiddenText,
                                enabled = hiddenText.isNotBlank(),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "本文に入れる",
                                )
                            }
                        },
                        isError = hiddenTextTooLong,
                        supportingText = if (hiddenTextTooLong) {
                            { Text("投稿の文字数の上限を超えるため入れられません") }
                        } else {
                            null
                        },
                        // 改行を入れられると Return でキーボードを閉じられないので、1行にして「完了」で閉じる。
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { dismissKeyboard() }),
                        shape = RoundedCornerShape(14.dp),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().avoidStaleAccessibilityFocus(),
                    placeholder = { Text("検索") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Default.Search, contentDescription = null)
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "検索文字を消去",
                                )
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // 打つたびに絞り込むので、「検索」キーはキーボードを閉じるだけにする。
                    keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (community != null && normalizedQuery.isBlank() && filter in setOf(EmojiPickerFilter.All, EmojiPickerFilter.Community)) {
                    CommunityEmojiStatus(community)
                }

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 42.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    // 重ねたカテゴリ列に最後の行が隠れないようにする（E3）。
                    contentPadding = PaddingValues(bottom = with(density) { footerHeightPx.toDp() }),
                ) {
                    if (selectingDefault) {
                        item(key = "default-like") {
                            EmojiPickerGridTile(
                                option = null,
                                selected = currentDefault == null,
                                onSelect = onTileClick,
                            )
                        }
                    }
                    visibleSections.forEach { section ->
                        item(
                            key = "title-${section.title}",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            EmojiPickerSectionTitle(section.title)
                        }
                        items(
                            items = section.options,
                            key = { "${section.title}-${it.key}" },
                        ) { option ->
                            EmojiPickerGridTile(
                                option = option,
                                selected = if (hiddenTextMode && onSelectWithHiddenText != null) {
                                    option.key == hiddenTextCarrier.key
                                } else {
                                    selectingDefault && option.key == currentDefault?.key
                                },
                                onSelect = onTileClick,
                                onLongPress = toggleFavorite.takeIf { !selectingDefault },
                            )
                        }
                    }

                    if (visibleSections.all { it.options.isEmpty() }) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            if (normalizedQuery.isNotBlank() && discoveryState.isLoading) {
                                Row(
                                    modifier = Modifier.padding(vertical = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text(
                                        text = "公開絵文字を検索中…",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            } else {
                                Text(
                                    text = "一致する絵文字はありません",
                                    modifier = Modifier.padding(vertical = 24.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }

            }

            favoriteNotice?.let { notice ->
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset { IntOffset(0, -(hiddenPx + footerHeightPx)) }
                        .padding(bottom = 8.dp),
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                ) {
                    Text(
                        text = notice.text,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            // カテゴリ列はシートのいま見えている下端に重ねる。値は配置の段階でだけ読む（E2）。
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset { IntOffset(0, -hiddenPx) }
                    .onSizeChanged { footerHeightPx = it.height }
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EmojiCategoryButton(
                    icon = "",
                    iconVector = Icons.Default.History,
                    label = "すべてとよく使う項目",
                    selected = filter == EmojiPickerFilter.All,
                    onClick = { select(EmojiPickerFilter.All) },
                )
                EmojiCategoryButton(
                    icon = "",
                    iconVector = Icons.Default.Star,
                    label = "お気に入り",
                    selected = filter == EmojiPickerFilter.Favorites,
                    onClick = { select(EmojiPickerFilter.Favorites) },
                )
                if (community != null) {
                    EmojiCategoryButton(
                        icon = "🏠",
                        customImageUrl = community.emojis.firstOrNull()?.imageUrl,
                        label = COMMUNITY_SECTION_TITLE,
                        selected = filter == EmojiPickerFilter.Community,
                        onClick = { select(EmojiPickerFilter.Community) },
                    )
                }
                EmojiCategoryButton(
                    icon = "✦",
                    customImageUrl = savedCustomEmojis.firstOrNull()?.imageUrl,
                    label = "カスタム絵文字",
                    selected = filter == EmojiPickerFilter.Custom,
                    onClick = { select(EmojiPickerFilter.Custom) },
                )
                STANDARD_EMOJI_CATEGORIES.forEach { category ->
                    EmojiCategoryButton(
                        icon = category.icon,
                        label = category.label,
                        selected = filter == EmojiPickerFilter.Category(category),
                        onClick = { select(EmojiPickerFilter.Category(category)) },
                    )
                }
            }
        }
    }
}

/** 長押しでお気に入りを付け外ししたときの短い知らせ。同じ文言が続いても出し直せるよう、毎回別の値にする。 */
private class FavoriteNotice(val text: String)

private const val FAVORITE_NOTICE_MILLIS = 1_600L

private const val COMMUNITY_SECTION_TITLE = "このコミュニティ"

/** グループのコミュニティの絵文字（Buzz の kind 30030 `buzz:custom-emoji` の和集合）。 */
internal data class CommunityEmojiPickerSource(
    val emojis: List<CustomEmoji>,
    val isLoading: Boolean,
    /** 一度も読めていない。 */
    val failed: Boolean,
    /** 一覧が上限で切れているかもしれない。 */
    val truncated: Boolean,
    val onRetry: () -> Unit,
)

/** コミュニティの絵文字の読み込み中・失敗の表示。読めた一覧があればそれを出したまま、何も出さない。 */
@Composable
private fun CommunityEmojiStatus(source: CommunityEmojiPickerSource) {
    val text = when {
        source.failed -> "コミュニティの絵文字を読み込めませんでした"
        source.isLoading && source.emojis.isEmpty() -> "コミュニティの絵文字を読み込み中…"
        source.truncated -> "コミュニティの絵文字が多いため、一部だけ表示しています"
        else -> return
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (source.isLoading) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (source.failed && !source.isLoading) TextButton(onClick = source.onRetry) { Text("再試行") }
    }
}

/** 絵文字セット画面を開くボタン。リアクションのプルダウンと絵文字シートの右上に置く。 */
@Composable
internal fun EmojiSetsButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    // プルダウンの見出し「最近使ったリアクション」と1行に並ぶよう、余白と文字を小さめにする。
    TextButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Icon(
            imageVector = Icons.Default.EmojiEmotions,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.size(4.dp))
        Text("絵文字セット", style = MaterialTheme.typography.labelMedium)
    }
}

internal const val HIDDEN_TEXT_DEFAULT_CARRIER = "🥟"

@Composable
private fun HiddenTextButton(active: Boolean, onClick: () -> Unit) {
    // 隠し機能らしく 🥟 だけを置く（Nostr では 🥟 に隠すのが慣例）。使っていない間は薄く、使っている間は丸い背景を付けてはっきり出す。
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (active) "ないしょ話をやめる" else "ないしょ話" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = HIDDEN_TEXT_DEFAULT_CARRIER,
            fontSize = 18.sp,
            modifier = Modifier.alpha(if (active) 1f else 0.45f),
        )
    }
}

/** 検索候補。登録済み → 公開セットの順で、同じ絵文字は1つにする。セットのアドレスも付ける。 */
internal fun customEmojiSearchOptions(
    registered: List<CustomEmoji>,
    published: List<PublishedEmojiSet>,
    setAddressOf: (CustomEmoji) -> EmojiSetAddress? = { null },
): List<ReactionOption.Custom> =
    (
        registered.map { ReactionOption.Custom(it.shortcode, it.imageUrl, setAddressOf(it)) } +
            published.flatMap { set -> set.emojis.map { ReactionOption.Custom(it.shortcode, it.imageUrl, set.address) } }
        )
        .distinctBy { it.key }

private fun EmojiPreferences.toReactionOption(emoji: CustomEmoji) =
    ReactionOption.Custom(emoji.shortcode, emoji.imageUrl, setAddressOf(emoji))

@Composable
private fun EmojiPickerSectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * ピッカー上部の「デフォルト」の行。通常は今のデフォルトと「変更」、選ぶ状態では案内と「キャンセル」を出す。
 */
@Composable
private fun DefaultReactionHeader(
    current: ReactionOption?,
    selecting: Boolean,
    onStartSelecting: () -> Unit,
    onCancel: () -> Unit,
    emojiSetsButton: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selecting) {
            Text(
                text = "デフォルトにする絵文字を選ぶ",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancel) { Text("キャンセル") }
        } else {
            Text(
                text = "デフォルト",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .semantics { contentDescription = current.defaultReactionLabel() },
                contentAlignment = Alignment.Center,
            ) {
                ReactionOptionIcon(current, emojiSize = 20.sp, imageSize = 22.dp)
            }
            TextButton(onClick = onStartSelecting) { Text("変更") }
            Spacer(modifier = Modifier.weight(1f))
            emojiSetsButton?.invoke()
        }
    }
}

/** デフォルトのリアクションの名前。`null` はいいね。 */
internal fun ReactionOption?.defaultReactionLabel(): String = when (this) {
    null -> "いいね（＋）"
    is ReactionOption.Unicode -> value
    is ReactionOption.Custom -> ":${shortcode}:"
}

/** リアクションのアイコン。`null` はいいね（❤️）。 */
@Composable
internal fun ReactionOptionIcon(
    option: ReactionOption?,
    emojiSize: androidx.compose.ui.unit.TextUnit,
    imageSize: androidx.compose.ui.unit.Dp,
    maxDecodeSizePx: Int? = null,
) {
    when (option) {
        null -> Text(text = "❤️", fontSize = emojiSize)
        is ReactionOption.Unicode -> Text(text = option.value, fontSize = emojiSize)
        is ReactionOption.Custom -> CustomEmojiImage(
            url = option.imageUrl,
            shortcode = option.shortcode,
            contentDescription = null,
            maxDecodeSizePx = maxDecodeSizePx,
            modifier = Modifier.size(imageSize),
        )
    }
}

/** [option] が `null` のタイルは「いいね（＋）」。デフォルトを選ぶときだけ出す。 */
@Composable
private fun EmojiPickerGridTile(
    option: ReactionOption?,
    selected: Boolean,
    onSelect: (ReactionOption?) -> Unit,
    /** 長押し（お気に入りの付け外し）。null なら長押しは何もしない。 */
    onLongPress: ((ReactionOption) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val decodeSizePx = remember(density) { with(density) { 30.dp.roundToPx() } }
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .combinedClickable(
                onClick = { onSelect(option) },
                onLongClickLabel = if (onLongPress != null && option != null) "お気に入りを切り替え" else null,
                onLongClick = if (onLongPress != null && option != null) {
                    { onLongPress(option) }
                } else {
                    null
                },
            )
            .semantics {
                contentDescription = option.defaultReactionLabel()
            },
        contentAlignment = Alignment.Center,
    ) {
        ReactionOptionIcon(option, emojiSize = 27.sp, imageSize = 30.dp, maxDecodeSizePx = decodeSizePx)
    }
}

@Composable
private fun EmojiCategoryButton(
    icon: String,
    iconVector: ImageVector? = null,
    customImageUrl: String? = null,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    val decodeSizePx = remember(density) { with(density) { 24.dp.roundToPx() } }
    val customImageHeaders = customImageUrl?.let { LocalEmojiImageHeaders.current(it) }
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (iconVector != null) {
            Icon(
                imageVector = iconVector,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (customImageUrl != null && customImageHeaders != null) {
            NetworkImage(
                url = customImageUrl,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                maxDecodeSizePx = decodeSizePx,
                headers = customImageHeaders,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Text(
                text = icon,
                fontSize = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
