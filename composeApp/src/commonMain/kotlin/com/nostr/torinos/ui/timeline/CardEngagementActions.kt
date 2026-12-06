package com.nostr.torinos.ui.timeline

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.account.SignerException
import com.nostr.torinos.engagement.EngagementOperationId
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.EngagementStore
import com.nostr.torinos.engagement.NoteEngagementCommand
import com.nostr.torinos.engagement.NoteEngagementState
import com.nostr.torinos.engagement.NoteTarget
import com.nostr.torinos.engagement.PendingEngagementRegistry
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.network.RelayStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** カードの操作の失敗。アプリ全体のスナックバーで出す。 */
data class EngagementNotice(val accountPubkey: String, val message: String)

object EngagementNotices {
    private val notices = MutableSharedFlow<EngagementNotice>(extraBufferCapacity = 16)
    val results: SharedFlow<EngagementNotice> = notices.asSharedFlow()

    fun report(notice: EngagementNotice) {
        notices.tryEmit(notice)
    }
}

/**
 * 画面の状態を持たない一覧（検索結果・ブックマーク）のカードの操作。いいね・絵文字・リポストと、その取り消し。
 * フィードの `FeedController.runEngagementOperation` と同じ流れにする。
 *
 * 1. 押した時点の状態（[stateOf]）に操作を当て、変わらなければ何もしない（送信中にもう一度押したときなど）。
 * 2. 送信中の操作をアカウント共有の [PendingEngagementRegistry] に入れる。件数・選択色はここから投影され、
 *    フィードやポスト詳細でも同じ表示になる。
 * 3. 署名・送信し、送ったイベントを共有の [EngagementStore] に入れてから送信中の操作を外す。
 * 4. 失敗したら表示が元に戻り、[EngagementNotices] で理由を出す（署名器の失敗はその理由）。
 */
internal class CardEngagementActions(
    private val scope: CoroutineScope,
    /** ログイン中のアカウント。null なら何もしない。 */
    private val sessionId: String?,
    private val accountPubkey: String?,
    private val stateOf: (eventId: String) -> NoteEngagementState,
    private val onChanged: () -> Unit = {},
    private val ownerTag: String,
    private val coordinator: NoteEngagementCoordinator,
    private val store: EngagementStore = EngagementStore.shared,
    private val writableRelays: () -> Set<String> = { RelayStore.writableRelayUrlsSnapshot().toSet() },
) {
    constructor(
        scope: CoroutineScope,
        session: AccountSession?,
        stateOf: (eventId: String) -> NoteEngagementState,
        onChanged: () -> Unit = {},
        ownerTag: String,
    ) : this(scope, session?.sessionId, session?.pubkey, stateOf, onChanged, ownerTag, NoteEngagementCoordinator(session?.signer))

    private val pendingOperations = PendingEngagementRegistry.forSession(sessionId)
    private var nextOperationId = 0

    fun react(event: NostrEvent) = run(
        event.id,
        EngagementRequest.AddLike,
        NoteEngagementCommand.AddLike(NoteTarget(event.id, event.pubkey)),
        "リアクションの送信に失敗しました",
    )

    fun unreact(eventId: String) {
        val reactionEventId = stateOf(eventId).ownLikeEventId ?: return
        run(eventId, EngagementRequest.RemoveLike, NoteEngagementCommand.RemoveReaction(reactionEventId), "リアクションの解除に失敗しました")
    }

    fun reactWithEmoji(event: NostrEvent, option: ReactionOption) = run(
        event.id,
        EngagementRequest.AddEmoji(option),
        NoteEngagementCommand.AddEmoji(NoteTarget(event.id, event.pubkey), option),
        "リアクションの送信に失敗しました",
    )

    fun unreactWithEmoji(eventId: String, option: ReactionOption) {
        val reactionEventId = stateOf(eventId).ownEmojiReactionEventIds[option.key] ?: return
        run(eventId, EngagementRequest.RemoveEmoji(option), NoteEngagementCommand.RemoveReaction(reactionEventId), "リアクションの解除に失敗しました")
    }

    fun repost(event: NostrEvent) = run(
        event.id,
        EngagementRequest.AddRepost,
        NoteEngagementCommand.AddRepost(event),
        "リポストの送信に失敗しました",
    )

    fun unrepost(eventId: String) {
        val repostEventId = stateOf(eventId).ownRepostEventId ?: return
        run(eventId, EngagementRequest.RemoveRepost, NoteEngagementCommand.RemoveRepost(repostEventId), "リポストの解除に失敗しました")
    }

    private fun run(
        eventId: String,
        request: EngagementRequest,
        command: NoteEngagementCommand,
        failureMessage: String,
    ) {
        val pubkey = accountPubkey ?: return
        val operationId = EngagementOperationId("$ownerTag-${++nextOperationId}")
        val before = stateOf(eventId)
        val optimistic = coordinator.begin(before, operationId, request)
        if (optimistic == before) return
        optimistic.pendingOperations[request.slot]?.let {
            pendingOperations.put(eventId, request.slot, it.copy(deliveryRelayUrls = writableRelays()))
        }
        onChanged()
        scope.launch {
            var failure: Throwable? = null
            try {
                val published = coordinator.execute(command).getOrThrow()
                store.observeLocal(published, sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failure = error
            } finally {
                pendingOperations.remove(eventId, operationId)
                onChanged()
            }
            failure?.let { error ->
                EngagementNotices.report(EngagementNotice(pubkey, (error as? SignerException)?.message ?: failureMessage))
            }
        }
    }
}
