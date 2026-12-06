package com.nostr.torinos.ui.timeline

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.EngagementSlot
import com.nostr.torinos.engagement.EngagementStore
import com.nostr.torinos.engagement.NoteEngagementState
import com.nostr.torinos.engagement.PendingEngagementRegistry
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.RelayPublishResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** 検索結果・ブックマークの一覧のカードの操作（フィードと同じ流れ）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class CardEngagementActionsTest {
    private val me = "f".repeat(64)
    private val author = "a".repeat(64)
    private val note = NostrEvent("1".repeat(64), author, 100, 1, emptyList(), "hello", "sig")

    private class FakeSigner(override val pubkey: String) : AccountSigner {
        var counter = 0
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = plaintext
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String) = payload
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("e".repeat(63) + counter++, pubkey, createdAt ?: 200, kind, tags, content, "sig")
    }

    @Test
    fun likeShowsAsPendingUntilSentThenLandsInTheStore() = runTest {
        val sessionId = "card-test-like"
        val store = EngagementStore()
        // 一覧（検索結果・ブックマーク）が表示中の投稿として追っている状態にする。
        val owner = Any()
        store.retain(owner, setOf(note.id))
        val gate = CompletableDeferred<Unit>()
        val actions = CardEngagementActions(
            scope = backgroundScope,
            sessionId = sessionId,
            accountPubkey = me,
            stateOf = { NoteEngagementState() },
            ownerTag = "t",
            coordinator = NoteEngagementCoordinator(FakeSigner(me), publisher = { _, _ ->
                gate.await()
                RelayPublishResult(setOf("wss://a"), emptyMap())
            }),
            store = store,
            writableRelays = { setOf("wss://a") },
        )
        val pending = PendingEngagementRegistry.forSession(sessionId)

        actions.react(note)
        // 押した時点で送信中の操作に入る（件数と選択色はここから出る）。
        assertEquals(EngagementRequest.AddLike, pending.operations(note.id)[EngagementSlot.Reaction]?.request)

        gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(pending.operations(note.id).isEmpty())
        assertEquals(1, store.snapshot(note.id)?.reactions?.size)
    }

    @Test
    fun failureClearsPendingAndReports() = runTest {
        val sessionId = "card-test-fail"
        val notices = mutableListOf<EngagementNotice>()
        backgroundScope.launch { EngagementNotices.results.collect { notices += it } }
        testScheduler.runCurrent()
        val actions = CardEngagementActions(
            scope = backgroundScope,
            sessionId = sessionId,
            accountPubkey = me,
            stateOf = { NoteEngagementState() },
            ownerTag = "t",
            coordinator = NoteEngagementCoordinator(FakeSigner(me), publisher = { _, _ -> RelayPublishResult(emptySet(), mapOf("wss://a" to "down")) }, relayHint = { "wss://a" }),
            store = EngagementStore(),
            writableRelays = { setOf("wss://a") },
        )

        actions.repost(note.copy(tags = listOf(listOf("-"))))
        testScheduler.runCurrent()

        assertTrue(PendingEngagementRegistry.forSession(sessionId).operations(note.id).isEmpty())
        assertEquals(listOf("リポストの送信に失敗しました"), notices.filter { it.accountPubkey == me }.map { it.message })
    }

    @Test
    fun guestDoesNothing() = runTest {
        val actions = CardEngagementActions(
            scope = backgroundScope,
            sessionId = null,
            accountPubkey = null,
            stateOf = { NoteEngagementState() },
            ownerTag = "t",
            coordinator = NoteEngagementCoordinator(null),
        )
        actions.react(note)
        assertNull(PendingEngagementRegistry.forSession(null).operations(note.id)[EngagementSlot.Reaction])
    }
}
