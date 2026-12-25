package com.nostr.torinos.ui.post

import com.nostr.torinos.ui.components.perform
import com.nostr.torinos.ui.components.HapticCue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.nostr.torinos.ui.components.fullScreenDialogProperties
import com.nostr.torinos.MaxContentWidth
import com.nostr.torinos.model.NoteContext
import com.nostr.torinos.ui.channel.ComposerRelayContext
import com.nostr.torinos.model.ReplyTarget
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.model.encodeNevent
import com.nostr.torinos.emoji.CustomEmoji
import com.nostr.torinos.network.EventByIdFetcher
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.ui.components.RelayMultiSelectDialog
import com.nostr.torinos.ui.components.rememberDismissKeyboard
import com.nostr.torinos.ui.components.rememberClipboardImageReader
import com.nostr.torinos.ui.components.rememberOptimizedImagePickerLauncher
import kotlin.math.max
import kotlinx.coroutines.delay
import com.nostr.torinos.ui.components.DismissKeyboardOnLeave

private const val KEYBOARD_DISMISS_DELAY_MS = 300L

/** `PostSheet` を開く時点で、共有 `PostViewModel` の入力状態をどう扱うか。 */
enum class PostSheetInitialState {
    /** 新規の投稿。入力状態を空にする（返信・引用・新規シートの通常起動）。 */
    Reset,

    /** 簡易コンポーザーからの展開。入力中の本文をそのまま引き継ぐ。 */
    KeepCurrent,

    /** ローカル下書きの復元。`initialMemo` があればそれを復元する。 */
    RestoreMemo,
}

@Composable
fun PostSheet(
    onDismiss: () -> Unit,
    onOpened: () -> Unit = {},
    onDraftSaved: () -> Unit,
    replyTarget: ReplyTarget? = null,
    replyToPreview: String? = null,
    quoteToId: String? = null,
    quoteToPubkey: String? = null,
    quoteToPreview: String? = null,
    quoteArticle: PostQuote? = null,
    noteContext: NoteContext = NoteContext.Timeline,
    /** チャンネル返信の送信先の初期選択と推奨リレー(第16.14節)。 */
    relayContext: ComposerRelayContext? = null,
    initialMemo: PostMemoData? = null,
    initialMemoRestoreMessage: String? = null,
    initialState: PostSheetInitialState = PostSheetInitialState.Reset,
    autoFocus: Boolean = false,
    preserveLocalDraftOnNavigation: Boolean = true,
    onOpenCustomEmojiSettings: (PostMemoData?) -> Unit = {},
    viewModel: PostViewModel? = null,
) {
    val postViewModel = viewModel ?: accountSessionViewModel(
        key = "post-composer",
    ) { accountSession -> PostViewModel(accountSession) }
    val state by postViewModel.state.collectAsState()
    val textFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard = rememberDismissKeyboard()
    var isTextFocused by remember { mutableStateOf(false) }
    var isClosing by remember { mutableStateOf(false) }
    var showRelaySettingsDialog by remember { mutableStateOf(false) }
    var showDraftListSheet by remember { mutableStateOf(false) }
    var showSaveDraftDialog by remember { mutableStateOf(false) }
    var isWaitingToShowSaveDraftDialog by remember { mutableStateOf(false) }
    var selectedDraft by remember { mutableStateOf<PostMemoData?>(null) }
    var postRelayUrls by remember { mutableStateOf<Set<String>?>(initialMemo?.selectedRelayUrls ?: postViewModel.state.value.selectedRelayUrls ?: relayContext?.initialRelayUrls) }
    LaunchedEffect(postRelayUrls) { postViewModel.onComposerRelaysChanged(postRelayUrls) }
    val activeMemo = selectedDraft ?: initialMemo
    val activeNoteContext = selectedDraft?.let { memo ->
        memo.channelId?.takeIf { it.isNotBlank() }?.let(NoteContext::Channel)
            ?: NoteContext.Timeline
    } ?: noteContext
    val activeReplyTarget = if (selectedDraft != null) {
        selectedDraft?.restoreReplyTarget(activeNoteContext)
    } else {
        replyTarget ?: initialMemo?.restoreReplyTarget(noteContext)
    }
    // 下書きには返信先の本文がないので、返信先を戻したときは投稿を取得して欄に出す。
    val replyPreviewSource = replyPreviewSource(selectedDraft, replyToPreview, activeReplyTarget)
    val fetchedReplyPreview by produceState<ReplyPreview>(ReplyPreview.Loading, replyPreviewSource) {
        value = ReplyPreview.Loading
        if (replyPreviewSource is ReplyPreviewSource.Fetch) {
            val fetcher = EventByIdFetcher()
            value = loadReplyPreview(replyPreviewSource.parent) { ids, target, onEvent -> fetcher.fetch(ids, target, onEvent) }
        }
    }
    val replyPreviewText = when (replyPreviewSource) {
        is ReplyPreviewSource.Given -> replyPreviewSource.text
        is ReplyPreviewSource.Fetch -> when (val preview = fetchedReplyPreview) {
            ReplyPreview.Loading -> "読み込み中…"
            is ReplyPreview.Loaded -> preview.text
            ReplyPreview.Unavailable -> "返信先の投稿を取得できませんでした"
        }
        ReplyPreviewSource.None -> null
    }
    val pickImage = rememberOptimizedImagePickerLauncher { image ->
        if (image != null) {
            postViewModel.uploadAndAppendImage(
                bytes = image.uploadBytes,
                mimeType = image.mimeType,
                previewBytes = image.previewBytes,
            )
        }
    }
    val pasteImage = rememberClipboardImageReader { image ->
        if (image != null) {
            postViewModel.uploadAndAppendImage(
                bytes = image.uploadBytes,
                mimeType = image.mimeType,
                previewBytes = image.previewBytes,
            )
        } else {
            postViewModel.showImagePasteError()
        }
    }

    fun closeOverlay(onClosed: () -> Unit) {
        if (isClosing) return
        isClosing = true
        dismissKeyboard()
        onClosed()
    }

    fun requestCancel() {
        if (isClosing || showSaveDraftDialog || isWaitingToShowSaveDraftDialog) return
        if (state.hasDraftContent) {
            dismissKeyboard()
            isWaitingToShowSaveDraftDialog = true
        } else {
            closeOverlay(onDismiss)
        }
    }

    fun saveDraft() {
        if (!state.canSaveMemo) return
        postViewModel.saveMemo(activeReplyTarget, activeNoteContext) {
            showDraftListSheet = false
            closeOverlay {
                onDismiss()
                onDraftSaved()
            }
        }
    }

    fun openCustomEmojiSettings() {
        val draft = if (preserveLocalDraftOnNavigation) {
            postViewModel.currentMemoSnapshot(activeReplyTarget, activeNoteContext)
        } else {
            null
        }
        closeOverlay { onOpenCustomEmojiSettings(draft) }
    }

    LaunchedEffect(isWaitingToShowSaveDraftDialog) {
        if (isWaitingToShowSaveDraftDialog) {
            delay(KEYBOARD_DISMISS_DELAY_MS)
            isWaitingToShowSaveDraftDialog = false
            if (!isClosing) showSaveDraftDialog = true
        }
    }

    // KeepCurrent は最初の一回だけ初期化を飛ばす。シート内で下書き一覧から選んだ場合は復元する。
    var initialStateApplied by remember { mutableStateOf(false) }
    LaunchedEffect(activeMemo, activeReplyTarget, activeNoteContext) {
        val firstInitialization = !initialStateApplied
        val keepCurrent = initialState == PostSheetInitialState.KeepCurrent &&
            !initialStateApplied &&
            selectedDraft == null
        initialStateApplied = true
        if (!keepCurrent && activeMemo != null) {
            postViewModel.restoreMemo(
                activeMemo,
                if (selectedDraft != null) "下書きを復元しました" else initialMemoRestoreMessage,
            )
        } else if (!keepCurrent) {
            postViewModel.reset()
        }
        if (selectedDraft == null && quoteToId != null) {
            postViewModel.addQuote(PostQuote(
                quoteToId,
                "nostr:${encodeNevent(quoteToId, authorPubkey = quoteToPubkey)}",
                quoteToPreview.orEmpty().take(MAX_QUOTE_PREVIEW_CHARS),
            ))
        }
        if (selectedDraft == null && quoteArticle != null) postViewModel.addQuote(quoteArticle)
        if (firstInitialization) onOpened()
    }

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            // Draw the sheet for at least one frame before starting the keyboard animation.
            withFrameNanos { }
            if (!isClosing && !isTextFocused) {
                textFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }
    }

    Dialog(
        onDismissRequest = ::requestCancel,
        properties = fullScreenDialogProperties(),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f))
                    .clickable(onClick = ::requestCancel),
            )
            Surface(
                // PCブラウザなどの横長画面では、アプリ本体と同じ中央の列に合わせる。
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxHeight()
                    .widthIn(max = MaxContentWidth)
                    .fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                PostSheetContent(
                    state = state,
                    replyToPreview = replyPreviewText,
                    onDismiss = ::requestCancel,
                    onCursorChange = postViewModel::onCursorChange,
                    onOpenDrafts = {
                        dismissKeyboard()
                        showDraftListSheet = true
                    },
                    onPickImage = pickImage,
                    onPasteImage = pasteImage,
                    onOpenRelaySettings = { showRelaySettingsDialog = true },
                    onOpenCustomEmojiSettings = ::openCustomEmojiSettings,
                    onContentWarningChange = postViewModel::onContentWarningChange,
                    onTextChange = postViewModel::onTextChange,
                    onCustomEmojiInserted = postViewModel::onCustomEmojiInserted,
                    textFocusRequester = textFocusRequester,
                    onTextFocusChanged = { isTextFocused = it },
                    onRemoveImage = postViewModel::removeImage,
                    onPost = {
                        postViewModel.post(
                            replyTarget = activeReplyTarget,
                            noteContext = activeNoteContext,
                            relayUrls = postRelayUrls ?: RelayStore.writableRelayUrlsSnapshot(),
                        )
                    }
                )
            }
            if (isWaitingToShowSaveDraftDialog || showSaveDraftDialog) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (isWaitingToShowSaveDraftDialog) {
                                Color.Black.copy(alpha = 0.32f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                )
            }
        }
    }

    if (showRelaySettingsDialog) {
        PostRelaySettingsDialog(
            recommendedRelayUrls = relayContext?.recommendedRelayUrls.orEmpty(),
            selectedRelayUrls = postRelayUrls ?: RelayStore.writableRelayUrlsSnapshot().toSet(),
            onSelectionChange = { postRelayUrls = it },
            onDismiss = { showRelaySettingsDialog = false },
        )
    }

    if (showDraftListSheet) {
        DraftListSheet(
            onDismiss = { if (!state.isSavingMemo) showDraftListSheet = false },
            onDraftClick = { memo ->
                if (!state.isSavingMemo) {
                    selectedDraft = memo
                    showDraftListSheet = false
                }
            },
            onSaveDraft = ::saveDraft,
            canSaveDraft = state.canSaveMemo,
            isSavingDraft = state.isSavingMemo,
            saveError = state.error,
        )
    }

    if (showSaveDraftDialog) {
        Dialog(
            onDismissRequest = {
                if (!state.isSavingMemo) showSaveDraftDialog = false
            },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        state.error?.let { error ->
                            Text(
                                text = error,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            onClick = ::saveDraft,
                            enabled = state.canSaveMemo,
                        ) {
                            if (state.isSavingMemo) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Text("下書きに保存")
                            }
                        }
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            onClick = { closeOverlay(onDismiss) },
                            enabled = !state.isSavingMemo,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        ) {
                            Text("保存せず閉じる")
                        }
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            onClick = { showSaveDraftDialog = false },
                            enabled = !state.isSavingMemo,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        ) {
                            Text("編集を続ける")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PostSheetContent(
    state: PostState,
    replyToPreview: String?,
    onDismiss: () -> Unit,
    onOpenDrafts: () -> Unit,
    onCursorChange: (Int, Int) -> Unit,
    onPickImage: () -> Unit,
    onPasteImage: () -> Unit,
    onOpenRelaySettings: () -> Unit,
    onOpenCustomEmojiSettings: () -> Unit,
    onContentWarningChange: (Boolean) -> Unit,
    onTextChange: (String) -> Unit,
    onCustomEmojiInserted: (String, CustomEmoji) -> Unit,
    textFocusRequester: FocusRequester,
    onTextFocusChanged: (Boolean) -> Unit,
    onRemoveImage: (Int) -> Unit,
    onPost: () -> Unit,
) {
    DismissKeyboardOnLeave()
    val dismissKeyboard = rememberDismissKeyboard()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .padding(
                start = 16.dp,
                top = 12.dp,
                end = 16.dp,
                bottom = 12.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    dismissKeyboard()
                    onDismiss()
                },
            ) {
                Text("キャンセル", maxLines = 1)
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = {
                    dismissKeyboard()
                    onOpenDrafts()
                },
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text("下書き", maxLines = 1)
            }
            val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
            Button(
                onClick = { haptic.perform(HapticCue.Confirm); onPost() }, // docs/haptic-feedback-design.md
                enabled = state.canPost,
            ) {
                if (state.isPosting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("ポスト", maxLines = 1)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        if (state.quotes.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.quotes, key = { it.eventId }) { quote ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = MaterialTheme.shapes.small,
                            )
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "引用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = quote.displayPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        replyToPreview?.takeIf { it.isNotBlank() }?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = MaterialTheme.shapes.small,
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "返信先",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        ComposerBodyEditor(
            state = state,
            placeholder = "今何してる？",
            textModifier = Modifier.weight(1f),
            onPickImage = onPickImage,
            onPasteImage = onPasteImage,
            onOpenRelaySettings = onOpenRelaySettings,
            onOpenCustomEmojiSettings = onOpenCustomEmojiSettings,
            onContentWarningChange = onContentWarningChange,
            onTextChange = onTextChange,
            onCursorChange = onCursorChange,
            onCustomEmojiInserted = onCustomEmojiInserted,
            textFocusRequester = textFocusRequester,
            onTextFocusChanged = onTextFocusChanged,
            onRemoveImage = onRemoveImage,
            extraMessages = {
                state.memoMessage?.let { message ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            },
        )
    }
}

@Composable
private fun PostRelaySettingsDialog(
    recommendedRelayUrls: List<String>,
    selectedRelayUrls: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val relayEntries by RelayStore.entries.collectAsState()
    val writable = relayEntries.filter { it.enabled && it.write }.map { it.url }
    // チャンネル返信ではユーザー設定に無い推奨リレーも候補に出す。
    val candidates = (recommendedRelayUrls + writable + selectedRelayUrls).distinct()
    RelayMultiSelectDialog(
        title = "この投稿のリレー",
        candidates = candidates,
        selected = selectedRelayUrls,
        onSelectionChange = onSelectionChange,
        onDismiss = onDismiss,
        confirmLabel = "決定",
        noteForSelection = { selection ->
            when {
                recommendedRelayUrls.isEmpty() -> null
                recommendedRelayUrls.none { it in selection } ->
                    "チャンネルの推奨リレーがすべて外れています。他のクライアントから見えにくくなります。"
                else -> "チャンネルの推奨リレー: ${recommendedRelayUrls.size}件"
            }
        },
    )
}
