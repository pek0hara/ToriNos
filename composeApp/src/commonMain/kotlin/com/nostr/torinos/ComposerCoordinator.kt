package com.nostr.torinos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nostr.torinos.model.NoteContext
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReplyTarget
import com.nostr.torinos.model.TimelineReplyKind
import com.nostr.torinos.model.toReplyTarget
import com.nostr.torinos.model.withTimelineReplyKind
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.ui.channel.ComposerRelayContext
import com.nostr.torinos.ui.post.PostMemoData
import com.nostr.torinos.ui.post.PostSheetInitialState
import kotlin.time.Clock

/** 投稿UIの表示形態。簡易とシートが同時に開く不正状態を作らないため排他的にする。 */
internal enum class ComposerPresentation {
    Hidden,
    FeedInline,
    FullScreen,
}

/**
 * アカウントセッションをまたいで残す、投稿UIの再開要求。
 *
 * 鍵設定が完了するとアカウント状態が Anonymous から Active へ切り替わり、`AppSessionCoordinator` と
 * その `ComposerCoordinator` は作り直される。コーディネーター側に保存した要求は消えるため、
 * セッションより外側の階層でこのホルダーを保持する。
 */
internal class PendingComposerRequestHolder {
    private var newPostRequested = false
    var registeringPubkey by mutableStateOf<String?>(null)
        private set

    fun requestRegistration(pubkey: String?) {
        registeringPubkey = pubkey
    }

    fun consumeRegistration(pubkey: String): Boolean {
        if (registeringPubkey != pubkey) return false
        registeringPubkey = null
        newPostRequested = false
        return true
    }

    fun requestNewPost() {
        newPostRequested = true
    }

    /** 要求があれば true を返して同時に消費する。同じ要求は二度実行されない。 */
    fun consumeNewPost(): Boolean {
        val requested = newPostRequested
        newPostRequested = false
        return requested
    }

    fun clear() {
        registeringPubkey = null
        newPostRequested = false
    }
}

/** 投稿、返信、引用にまたがる一時状態の唯一の所有者。 */
internal class ComposerCoordinator(
    val pendingRequests: PendingComposerRequestHolder = PendingComposerRequestHolder(),
    /** kind 1 のノートへの返信の kind。返信を始めるときに読む。 */
    private val timelineReplyKind: () -> TimelineReplyKind = { DisplayPreferencesStore.timelineReplyKind.value },
) {
    var presentation by mutableStateOf(ComposerPresentation.Hidden)
        private set
    /** `presentation == FullScreen` のとき、`PostSheet` を開く時点の初期化方法。 */
    var sheetInitialState by mutableStateOf(PostSheetInitialState.Reset)
        private set
    var inputGeneration by mutableStateOf(0L)
        private set
    var openingGeneration by mutableStateOf(0L)
        private set
    private var offerPendingInputsOnOpening = true
    private var initializedOpening: Long? = null

    fun markInputInitialized() { initializedOpening = openingGeneration }

    private fun beginOpening(offerPendingInputs: Boolean = true) {
        openingGeneration++
        offerPendingInputsOnOpening = offerPendingInputs
    }

    fun shouldOfferPendingInputs(opening: Long): Boolean = opening == openingGeneration &&
        presentation != ComposerPresentation.Hidden && offerPendingInputsOnOpening
    /**
     * 簡易コンポーザーを「…」でフッターメニューへ切り替えた後も、その入力を保持しているか。
     * true の間は現在の画面の＋で同じ入力を再表示する。
     */
    var hasHeldInlineDraft by mutableStateOf(false)
        private set
    var showRegistrationProfile by mutableStateOf(false)
        private set

    fun resumeAfterKeySetup(pubkey: String, useFooterComposer: Boolean, resetPost: () -> Unit) {
        if (pendingRequests.consumeRegistration(pubkey)) {
            dismissPost()
            showRegistrationProfile = true
        } else if (pendingRequests.consumeNewPost()) {
            openNewPost(useFooterComposer, resetPost)
        }
    }

    fun completeRegistration(preparePost: (String) -> Unit) {
        if (!showRegistrationProfile) return
        showRegistrationProfile = false
        // 招待リンクから始めた人は、参加の確認を先に出す（最初の投稿の画面は挟まない）。
        if (com.nostr.torinos.chat.pendingInvites.invite.value != null) return
        clearPostContext(clearDraft = true)
        preparePost("Nostr、はじめました🐦")
        openFullScreen(PostSheetInitialState.KeepCurrent)
    }

    var showStatusComposer by mutableStateOf(false)
    var replyTarget by mutableStateOf<ReplyTarget?>(null)
    var replyToPreview by mutableStateOf<String?>(null)
    var quoteToId by mutableStateOf<String?>(null)
    var quoteToPubkey by mutableStateOf<String?>(null)
    var quoteToPreview by mutableStateOf<String?>(null)
    /** 記事一覧の「投稿フィードに共有」で引用する記事。投稿は naddr で記事を参照する。 */
    var quoteToArticle by mutableStateOf<com.nostr.torinos.ui.post.PostQuote?>(null)
    var replyNoteContext by mutableStateOf<NoteContext>(NoteContext.Timeline)
    /** チャンネル返信の送信先と relay hint(第16.14節)。通常投稿・タイムライン返信では null。 */
    var replyRelayContext by mutableStateOf<ComposerRelayContext?>(null)
    var localDraft by mutableStateOf<PostMemoData?>(null)

    /** A visible editor is authoritative, including a deliberately emptied body. */
    fun currentInputSnapshot(current: PostMemoData?): PostMemoData? {
        val held = if (presentation != ComposerPresentation.Hidden || hasHeldInlineDraft) current else localDraft
        // The initialized editor owns its quotes, including a relay draft selected in the sheet.
        // Applying the opening's single-quote context again would resurrect the previous quote.
        if (held != null) return held
        if (initializedOpening == openingGeneration) return null
        val base = if (quoteToId != null || quoteToArticle != null)
            PostMemoData("", emptyList(), null, null, 1, null, Clock.System.now().epochSeconds) else null
        return base?.copy(quoteEventId = quoteToId ?: base.quoteEventId, quotePubkey = quoteToPubkey ?: base.quotePubkey,
            quotePreview = quoteToPreview ?: base.quotePreview, quotes = listOfNotNull(quoteToArticle))
    }
    var journalToggleCalendarRequest by mutableStateOf(0)
    var showKeySetup by mutableStateOf(false)
    var pendingKeyAction by mutableStateOf<PendingKeyAction?>(null)

    /** ヘッダーの「ログイン」や「はじめよう」案内から、鍵設定だけを開く（ログイン後に何も再開しない）。 */
    fun openLogin() {
        pendingKeyAction = null
        showKeySetup = true
    }

    fun prepareQuote(event: NostrEvent) {
        clearPostContext(clearDraft = true)
        quoteToId = event.id
        quoteToPubkey = event.pubkey
        quoteToPreview = event.content.ifBlank { "投稿 ${event.id.take(8)}" }
    }

    fun prepareArticleQuote(quote: com.nostr.torinos.ui.post.PostQuote) {
        clearPostContext(clearDraft = true)
        quoteToArticle = quote
    }

    fun prepareReply(
        event: NostrEvent,
        preview: String?,
        noteContext: NoteContext,
    ): Boolean {
        val target = event.toReplyTarget(noteContext) ?: return false
        prepareReply(target, preview, noteContext)
        return true
    }

    fun prepareReply(
        target: ReplyTarget,
        preview: String?,
        noteContext: NoteContext,
        relayContext: ComposerRelayContext? = null,
    ) {
        inputGeneration++
        replyRelayContext = relayContext
        quoteToId = null
        quoteToPubkey = null
        quoteToPreview = null
        quoteToArticle = null
        replyTarget = target.withTimelineReplyKind(timelineReplyKind())
        replyToPreview = preview
        replyNoteContext = noteContext
    }

    /** 返信、引用、下書き復元など、既存導線から全画面の `PostSheet` を開く。 */
    fun openFullScreen(initialState: PostSheetInitialState = PostSheetInitialState.Reset, offerPendingInputs: Boolean = true) {
        // 展開（KeepCurrent）ならシートが入力を引き継ぎ、それ以外は新しい入力で始まるので、保持は終える。
        hasHeldInlineDraft = false
        beginOpening(offerPendingInputs)
        sheetInitialState = initialState
        presentation = ComposerPresentation.FullScreen
    }

    /** 新規投稿をシートで開始する内部処理。入口は設定を参照する [openNewPost] に統一する。 */
    private fun openNewPostSheet(initialState: PostSheetInitialState = PostSheetInitialState.Reset) {
        clearPostContext(clearDraft = false)
        openFullScreen(initialState)
    }

    /**
     * フィードと自分のジャーナルの＋。ローカル下書きがある場合はシートで復元する
     * （カスタム絵文字設定へ移動する間に退避した本文を失わないため）。
     * 「…」で保持した入力があれば、それをそのまま簡易コンポーザーに戻す。
     * どちらもない場合は投稿状態を空にして簡易コンポーザーを開く。
     */
    fun openNewPost(useFooterComposer: Boolean = true, resetPost: () -> Unit) {
        if (localDraft != null) {
            openNewPostSheet(PostSheetInitialState.RestoreMemo)
            return
        }
        // フッター投稿を使わない設定では全画面のシートを開く。
        if (!useFooterComposer) {
            openNewPostSheet()
            return
        }
        if (hasHeldInlineDraft) {
            hasHeldInlineDraft = false
            beginOpening()
            presentation = ComposerPresentation.FeedInline
            return
        }
        clearPostContext(clearDraft = true)
        resetPost()
        sheetInitialState = PostSheetInitialState.Reset
        beginOpening()
        presentation = ComposerPresentation.FeedInline
    }

    /** 簡易コンポーザーの△。本文を保ったまま `PostSheet` を開く。 */
    fun expandInline() {
        if (presentation != ComposerPresentation.FeedInline) return
        openFullScreen(PostSheetInitialState.KeepCurrent)
    }

    /**
     * FABの「…」とBack。簡易コンポーザーをフッターメニューへ切り替え、入力は保持する。
     * 送信中でも切り替えられる。完了は `ComposerHost` が処理し、成功すれば保持も終わる。
     */
    fun switchInlineToMenu() {
        if (presentation != ComposerPresentation.FeedInline) return
        hasHeldInlineDraft = true
        presentation = ComposerPresentation.Hidden
    }

    /**
     * 簡易コンポーザー、または「…」で保持中の入力を破棄する（画面遷移）。
     * 送信中は `reset()` しない。送信結果を失わず、その後の入力が古い結果で上書きされないよう、
     * 送信の完了側が世代で扱う。
     */
    fun closeInline(isPosting: Boolean, resetPost: () -> Unit) {
        if (presentation != ComposerPresentation.FeedInline && !hasHeldInlineDraft) return
        hasHeldInlineDraft = false
        clearPostContext(clearDraft = true)
        if (presentation == ComposerPresentation.FeedInline) presentation = ComposerPresentation.Hidden
        if (!isPosting) resetPost()
    }

    /** 表示だけを閉じる。ローカル下書きと返信コンテキストには触れない。 */
    fun hide() {
        presentation = ComposerPresentation.Hidden
    }

    fun dismissPost() {
        hasHeldInlineDraft = false
        clearPostContext(clearDraft = true)
        presentation = ComposerPresentation.Hidden
    }

    fun dismissKeySetup() {
        // 招待リンクから開いた鍵設定をやめたら、預かっていた招待も捨てる（また開かないように）。
        com.nostr.torinos.chat.pendingInvites.clear()
        pendingKeyAction = null
        pendingRequests.clear()
        clearPostContext(clearDraft = false)
        showKeySetup = false
    }

    fun clearPostContext(clearDraft: Boolean) {
        if (clearDraft) inputGeneration++
        if (clearDraft) localDraft = null
        replyTarget = null
        replyToPreview = null
        quoteToId = null
        quoteToPubkey = null
        quoteToPreview = null
        quoteToArticle = null
        replyNoteContext = NoteContext.Timeline
        replyRelayContext = null
    }
}

internal class ReplyResolutionTracker {
    private var generation = 0L

    fun begin(): Long = ++generation

    fun invalidate() {
        generation++
    }

    fun isCurrent(request: Long): Boolean = request == generation
}
