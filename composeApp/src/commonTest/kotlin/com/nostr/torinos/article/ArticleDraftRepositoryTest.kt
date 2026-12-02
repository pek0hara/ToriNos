package com.nostr.torinos.article

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.crypto.Nip44
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlin.test.*

class ArticleDraftRepositoryTest {
    @Test fun deletedMatometrTagSurvivesRelayDraftRoundTripAndPublication() = runTest {
        val signer = Signer(owner)
        lateinit var event: NostrEvent
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            send = { saved, targets -> event = saved; RelayPublishResult(targets.toSet(), emptyMap()) }, nowSeconds = { 100 })
        val draft = com.nostr.torinos.ui.article.updateArticleDraftTopics(
            ArticleDraft(ownerPubkey = owner, title = "まとめ", mode = ArticleDraftMode.MatometrStructured,
                references = listOf(MatometrReference("11".repeat(32))), topicsInput = "nostr"), "nostr")
        repository.save(draft)
        val restored = assertNotNull(decodeArticleDraft(event, signer))
        assertTrue(restored.isMatometr)
        assertFalse(restored.hasMatometrTag)
        assertEquals(draft.references, restored.references)
        assertEquals(draft.content, restored.content)
        val store = ArticleDraftStore(MemoryArticleStorage())
        val saved = store.save(restored, null)
        val published = ArticlePublisher(owner, signer, store, { listOf(relay) }, nowSeconds = { 100 },
            send = { _, targets -> RelayPublishResult(targets.toSet(), emptyMap()) }).publish(saved)
        assertFalse(published.event.tags.contains(listOf("t", "matometr")))
        assertTrue(published.event.tags.contains(listOf("t", "nostr")))
        assertFalse(published.event.content.endsWith("#matometr"))
    }

    private val owner = "aa".repeat(32)
    private val relay = "wss://draft.example"
    private open class Signer(override val pubkey: String) : AccountSigner {
        var signatures = 0
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = "encrypted:$plaintext"
        override suspend fun nip44Decrypt(content: String, peerPubkey: String): String {
            require(peerPubkey == pubkey && content.startsWith("encrypted:"))
            return content.removePrefix("encrypted:")
        }
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?): NostrEvent =
            NostrEvent((++signatures).toString().padStart(64, '0'), pubkey, createdAt!!, kind, tags, content, "signed")
    }
    private fun session(signals: List<SubscriptionSignal>) = object : SubscriptionSession {
        override val id = "test"
        override val signals = flowOf(*signals.toTypedArray())
        override suspend fun update(filters: List<com.nostr.torinos.model.NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() = Unit
    }
    @Test fun tenThousandJapaneseCharactersUseRealEncryptionAndOnlyOneCopyOfMarkdown() = runTest {
        val signer = object : Signer(owner) {
            override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = Nip44.encryptWithConversationKey(plaintext, ByteArray(32), ByteArray(32))
            override suspend fun nip44Decrypt(content: String, peerPubkey: String) = Nip44.decryptWithConversationKey(content, ByteArray(32))
        }
        val refs = (1..50).map { MatometrReference(it.toString(16).padStart(64, '0'), commentaryMarkdown = "\r\n説明\n") }
        val base = ArticleDraft(ownerPubkey = owner, mode = ArticleDraftMode.MatometrStructured, references = refs)
        val structured = base.copy(bodyMarkdown = "あ".repeat(10_000 - base.content.length - 2))
        val normal = ArticleDraft(ownerPubkey = owner, bodyMarkdown = "あ".repeat(10_000))
        for (draft in listOf(normal, structured).map { it.copy(title = "題".repeat(200), summary = "要".repeat(500), topicsInput = "話".repeat(500)) }) {
            assertEquals(10_000, draft.content.length)
            assertNull(validateArticleDraft(draft))
            lateinit var saved: NostrEvent
            val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) }, send = { event, targets ->
                saved = event; RelayPublishResult(targets.toSet(), emptyMap())
            }, nowSeconds = { 100 })
            repository.save(draft)
            val plaintext = signer.decrypt(saved.content, owner)
            assertTrue(plaintext.encodeToByteArray().size <= 65_535)
            val payload = articleJson.decodeFromString<ArticleDraftPayload>(plaintext)
            assertEquals("", payload.torinos!!.bodyMarkdown)
            assertTrue(payload.torinos.references.all { it.commentaryMarkdown.isEmpty() })
            val restored = decodeArticleDraft(saved, signer)!!
            assertEquals(draft.bodyMarkdown, restored.bodyMarkdown)
            assertEquals(draft.references, restored.references)
            assertEquals(draft.content, restored.content)
        }
    }
    @Test fun compactDraftsPreserveFreeMarkdownAndWhitespaceWhileLegacyDraftsStillLoad() = runTest {
        val signer = Signer(owner)
        val drafts = listOf(
            ArticleDraft(ownerPubkey = owner, bodyMarkdown = "    code\n"),
            ArticleDraft(ownerPubkey = owner, mode = ArticleDraftMode.MatometrMarkdown, bodyMarkdown = "\r\n導入\n#matometr\r\n"),
            ArticleDraft(ownerPubkey = owner, mode = ArticleDraftMode.MatometrStructured, bodyMarkdown = " \t\n",
                references = listOf(MatometrReference("11".repeat(32), commentaryMarkdown = "\r\n説明\n\n"),
                    MatometrReference("22".repeat(32), commentaryMarkdown = " \n"))),
        )
        for (draft in drafts) {
            lateinit var saved: NostrEvent
            val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) }, send = { event, urls ->
                saved = event; RelayPublishResult(urls.toSet(), emptyMap())
            }, nowSeconds = { 100 })
            repository.save(draft)
            val restored = decodeArticleDraft(saved, signer)!!
            assertEquals(draft.bodyMarkdown, restored.bodyMarkdown)
            assertEquals(draft.references, restored.references)
            val payload = articleJson.decodeFromString<ArticleDraftPayload>(signer.decrypt(saved.content, owner))
            val legacy = payload.copy(torinos = draft, torinosContentLayout = null)
            val restoredLegacy = decodeArticleDraft(saved.copy(content = signer.encryptToSelf(articleJson.encodeToString(legacy))), signer)!!
            assertEquals(draft.bodyMarkdown, restoredLegacy.bodyMarkdown)
            assertEquals(draft.references, restoredLegacy.references)
        }
    }
    @Test fun oneBrokenDraftDoesNotBlockHealthyDraftsAndIsReportedIndividually() = runTest {
        val signer = Signer(owner)
        val payload = ArticleDraftPayload(owner, 1, tags = listOf(listOf("d", "article"), listOf("title", "正常")), content = "本文")
        val healthy = signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", "healthy"), listOf("k", "30023")), 100)
        val broken = signer.sign("encrypted:broken-json", 31234,
            listOf(listOf("d", "broken"), listOf("k", "30023")), 100)
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) }, openSession = {
            session(listOf(SubscriptionSignal.Event(relay, healthy, false), SubscriptionSignal.Event(relay, broken, false),
                SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false)))
        }, validate = { true })
        val store = ArticleDraftStore(transport = repository)
        store.refreshDrafts(owner)
        val data = store.read(owner)
        assertEquals("正常", data.drafts.values.single().title)
        assertEquals("broken", data.relayDraftIssues.single().identifier)
        assertEquals(broken.id, data.relayDraftIssues.single().eventId)
    }
    @Test fun wrapsUnsignedArticleAndRestoresItsStructuredEditingFromTheRelay() = runTest {
        val signer = Signer(owner)
        val events = mutableListOf<NostrEvent>()
        val draft = ArticleDraft(ownerPubkey = owner, title = "まとめ", bodyMarkdown = "導入",
            mode = ArticleDraftMode.MatometrStructured,
            references = listOf(MatometrReference("11".repeat(32), commentaryMarkdown = "説明")), revision = 1)
        fun repository() = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { spec ->
                assertEquals(listOf("30023"), spec.filters.single().parentKindTags)
                session(events.map { SubscriptionSignal.Event(relay, it, false) } +
                    SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false))
            }, send = { event, targets -> events += event; RelayPublishResult(targets.toSet(), emptyMap()) },
            validate = { true }, nowSeconds = { 100 })
        repository().save(draft)
        val outer = events.single()
        assertEquals(31234, outer.kind)
        assertTrue(outer.content.startsWith("encrypted:"))
        assertTrue(listOf("k", "30023") in outer.tags)
        val unsigned = articleJson.decodeFromString<ArticleDraftPayload>(signer.decrypt(outer.content, owner))
        assertEquals(30023, unsigned.kind)
        assertEquals(draft.content, unsigned.content)
        val restored = repository().load().single()
        assertEquals(draft.references, restored.references)
        assertEquals(draft.bodyMarkdown, restored.bodyMarkdown)
        assertEquals(draft.articleIdentifier, restored.articleIdentifier)
        assertEquals("article-${draft.draftId}", restored.relayDraftIdentifier)
    }
    @Test fun deletedDraftDoesNotReturnWhenAnOlderRelayCopyArrives() = runTest {
        val signer = Signer(owner)
        var now = 100L
        val events = mutableListOf<NostrEvent>()
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { session(events.reversed().map { SubscriptionSignal.Event(relay, it, false) } +
                SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false)) },
            send = { event, targets -> events += event; RelayPublishResult(targets.toSet(), emptyMap()) },
            validate = { true }, nowSeconds = { now })
        val draft = ArticleDraft(ownerPubkey = owner, title = "下書き")
        repository.save(draft)
        now = 101
        repository.delete(draft)
        assertEquals("", events.last().content)
        assertEquals(events.first().tags, events.last().tags)
        assertTrue(repository.load().isEmpty())
    }
    @Test fun foreignUnsignedArticleCanBeEditedWithoutChangingItsDraftAddress() = runTest {
        val signer = Signer(owner)
        val payload = ArticleDraftPayload(owner, 1, tags = listOf(listOf("d", "article-address"), listOf("title", "他クライアント"), listOf("t", "matometr")),
            content = MatometrReference("11".repeat(32)).uri)
        val event = signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", "foreign-draft"), listOf("k", "30023")), 100)
        val restored = decodeArticleDraft(event, signer)!!
        assertEquals("foreign-draft", restored.relayDraftIdentifier)
        assertEquals("article-address", restored.articleIdentifier)
        assertEquals(ArticleDraftMode.MatometrMarkdown, restored.mode)
        assertEquals("他クライアント", restored.title)
        assertNull(decodeArticleDraft(event.copy(pubkey = "bb".repeat(32)), signer))
        assertNull(decodeArticleDraft(event.copy(tags = listOf(listOf("d", "foreign-draft"), listOf("k", "1"))), signer))
    }
    @Test fun relayRejectionAndIncompleteFetchAreFailuresRatherThanSavedOrEmptyDrafts() = runTest {
        val signer = Signer(owner)
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { session(listOf(SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.TimedOut), true))) },
            send = { _, _ -> RelayPublishResult(emptySet(), mapOf(relay to "rejected"), setOf(relay)) },
            validate = { true }, nowSeconds = { 100 })
        assertFailsWith<IllegalStateException> { repository.save(ArticleDraft(ownerPubkey = owner, title = "保持")) }
        assertFailsWith<IllegalStateException> { repository.load() }
    }
    @Test fun oneUnreachableRelayKeepsDraftsFromCompletedRelaysAndIsReported() = runTest {
        val signer = Signer(owner)
        val down = "wss://down.example"
        val payload = ArticleDraftPayload(owner, 1, tags = listOf(listOf("d", "article"), listOf("title", "残る")), content = "本文")
        val event = signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", "draft"), listOf("k", "30023")), 100)
        val repository = ArticleDraftRepository(signer, { setOf(relay, down) }, { listOf(relay) },
            openSession = { session(listOf(SubscriptionSignal.Event(relay, event, false),
                SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose, down to RelayOutcome.TimedOut), true))) },
            validate = { true })
        assertEquals(listOf("残る"), repository.load().map { it.title })
        assertEquals(listOf(down), repository.incompleteRelays)
    }
    @Test fun latestBlankDraftHidesOlderVersionsEvenInANewRepository() = runTest {
        val signer = Signer(owner)
        val draft = ArticleDraft(ownerPubkey = owner, title = "古い版")
        val payload = ArticleDraftPayload(owner, 1, tags = listOf(listOf("d", draft.articleIdentifier)), content = "本文")
        val old = signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", "draft"), listOf("k", "30023")), 100)
        val deleted = signer.sign("", 31234, old.tags, 101)
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { session(listOf(SubscriptionSignal.Event(relay, deleted, false), SubscriptionSignal.Event(relay, old, false),
                SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false))) },
            validate = { true })
        assertTrue(repository.load().isEmpty())
    }
    @Test fun firstEoseShowsDraftsWhileASlowRelayKeepsLoading() = runTest {
        val signer = Signer(owner)
        val slow = "wss://slow.example"
        suspend fun draftEvent(d: String, title: String, createdAt: Long): NostrEvent {
            val payload = ArticleDraftPayload(owner, createdAt, tags = listOf(listOf("d", "article-$d"), listOf("title", title)), content = "本文")
            return signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
                listOf(listOf("d", d), listOf("k", "30023")), createdAt)
        }
        val fast = draftEvent("a", "速いリレー", 100)
        val late = draftEvent("b", "遅いリレー", 100)
        val newer = draftEvent("a", "速いリレーの新しい版", 101)
        val repository = ArticleDraftRepository(signer, { setOf(relay, slow) }, { listOf(relay) },
            openSession = { session(listOf(SubscriptionSignal.Event(relay, fast, false), SubscriptionSignal.Eose(relay),
                SubscriptionSignal.Event(slow, late, false), SubscriptionSignal.Event(slow, newer, false), SubscriptionSignal.Eose(slow),
                SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose, slow to RelayOutcome.Eose), false))) },
            validate = { true })
        val progress = mutableListOf<List<String>>()
        val result = repository.loadProgressively { drafts -> progress += drafts.map { it.title }.sorted() }
        assertEquals(listOf(listOf("速いリレー"), listOf("速いリレーの新しい版", "遅いリレー").sorted()), progress)
        assertEquals(listOf("速いリレーの新しい版", "遅いリレー").sorted(), result.map { it.title }.sorted())
    }
    @Test fun noProgressIsReportedBeforeAnyRelayFinishes() = runTest {
        val signer = Signer(owner)
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { session(listOf(SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.TimedOut), true))) },
            validate = { true })
        var reported = false
        assertFailsWith<IllegalStateException> { repository.loadProgressively { reported = true } }
        assertFalse(reported)
    }
    @Test fun publishedArticleIdentifiersComeFromOwnLongFormEvents() = runTest {
        val signer = Signer(owner)
        val article = NostrEvent("ab".repeat(32), owner, 100, 30023, listOf(listOf("d", "published"), listOf("title", "公開済み")), "本文", "sig")
        val foreign = NostrEvent("cd".repeat(32), "bb".repeat(32), 100, 30023, listOf(listOf("d", "others")), "本文", "sig")
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { spec ->
                val filter = spec.filters.single()
                assertEquals(listOf(30023), filter.kinds)
                assertEquals(listOf(owner), filter.authors)
                session(listOf(SubscriptionSignal.Event(relay, article, false), SubscriptionSignal.Event(relay, foreign, false),
                    SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false)))
            }, validate = { true })
        assertEquals(setOf("published"), repository.loadPublishedIdentifiers())
    }
    @Test fun loadsFinishOnFetchCompletedEvenIfTheSignalStreamStaysOpen() = runTest {
        val signer = Signer(owner)
        val payload = ArticleDraftPayload(owner, 1, tags = listOf(listOf("d", "article"), listOf("title", "届いた")), content = "本文")
        val draft = signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", "draft"), listOf("k", "30023")), 100)
        val article = NostrEvent("ab".repeat(32), owner, 100, 30023, listOf(listOf("d", "published")), "本文", "sig")
        // A fetch that ends by timeout has been seen to leave its signal stream open after FetchCompleted.
        fun openAfterCompletion(event: NostrEvent) = object : SubscriptionSession {
            override val id = "test"
            override val signals = kotlinx.coroutines.flow.flow {
                emit(SubscriptionSignal.Event(relay, event, false))
                emit(SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false))
                kotlinx.coroutines.awaitCancellation()
            }
            override suspend fun update(filters: List<com.nostr.torinos.model.NostrFilter>, target: RelayTarget) = Unit
            override suspend fun close() = Unit
        }
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { spec -> openAfterCompletion(if (spec.filters.single().kinds == listOf(30023)) article else draft) },
            validate = { true })
        assertEquals(listOf("届いた"), repository.load().map { it.title })
        assertEquals(setOf("published"), repository.loadPublishedIdentifiers())
    }
    @Test fun slowRelaysAreNotWaitedForMoreThanOneSecondAfterTheFirstEose() = runTest {
        val signer = Signer(owner)
        val slow = "wss://slow.example"
        val down = "wss://down.example"
        val session = ScriptedSession { testScheduler.currentTime }
        session.send(SubscriptionSignal.Event(relay, draftEvent(signer, "a", "届いた", 100), false))
        session.send(SubscriptionSignal.Eose(relay))
        session.onFinish = mapOf(relay to RelayOutcome.Eose, slow to RelayOutcome.TimedOut,
            down to RelayOutcome.Closed("auth-required: x", RetryDisposition.RetryAfterAuth))
        val repository = ArticleDraftRepository(signer, { setOf(relay, slow, down) }, { listOf(relay) },
            openSession = { session }, validate = { true })
        assertEquals(listOf("届いた"), repository.load().map { it.title })
        assertEquals(1_000L, session.finishedAt)
        assertEquals(listOf(down, slow).sorted(), repository.incompleteRelays)
        // Only relays that may answer later are retried; one that wants authentication would refuse again.
        assertEquals(listOf(slow), repository.retryableRelays)
    }
    @Test fun relaysThatAllFinishAreNotCutShortAndNoEoseMeansNoCut() = runTest {
        val signer = Signer(owner)
        val session = ScriptedSession { testScheduler.currentTime }
        session.send(SubscriptionSignal.Eose(relay))
        session.complete(mapOf(relay to RelayOutcome.Eose))
        val repository = ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) },
            openSession = { session }, validate = { true })
        repository.load()
        assertNull(session.finishedAt)
        val silent = ScriptedSession { testScheduler.currentTime }
        silent.complete(mapOf(relay to RelayOutcome.TimedOut), timedOut = true)
        assertFailsWith<IllegalStateException> {
            ArticleDraftRepository(signer, { setOf(relay) }, { listOf(relay) }, openSession = { silent }, validate = { true }).load()
        }
        assertNull(silent.finishedAt)
    }
    @Test fun retryingOneRelayAddsItsDraftsKeepsTheOthersAndDoesNotDecryptThemAgain() = runTest {
        var decrypts = 0
        val signer = object : Signer(owner) {
            override suspend fun nip44Decrypt(content: String, peerPubkey: String): String {
                decrypts++
                return super.nip44Decrypt(content, peerPubkey)
            }
        }
        val slow = "wss://slow.example"
        val first = draftEvent(signer, "a", "最初の読み込み", 100)
        val late = draftEvent(signer, "b", "取り直しで届いた", 100)
        val targets = mutableListOf<RelayTarget>()
        val repository = ArticleDraftRepository(signer, { setOf(relay, slow) }, { listOf(relay) },
            openSession = { spec ->
                targets += spec.target
                if (targets.size == 1) session(listOf(SubscriptionSignal.Event(relay, first, false), SubscriptionSignal.Eose(relay),
                    SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose, slow to RelayOutcome.TimedOut), true)))
                else session(listOf(SubscriptionSignal.Event(slow, late, false), SubscriptionSignal.Eose(slow),
                    SubscriptionSignal.FetchCompleted(mapOf(slow to RelayOutcome.Eose), false)))
            }, validate = { true })
        repository.load()
        assertEquals(listOf(slow), repository.retryableRelays)
        decrypts = 0
        val retried = repository.loadFrom(setOf(slow))
        assertEquals(RelayTarget.Explicit(setOf(slow)), targets.last())
        assertEquals(listOf("取り直しで届いた", "最初の読み込み").sorted(), retried.map { it.title }.sorted())
        assertEquals(1, decrypts)
        assertTrue(repository.incompleteRelays.isEmpty())
        assertTrue(repository.retryableRelays.isEmpty())
    }
    @Test fun publishedIdentifiersDoNotWaitForASilentRelayEither() = runTest {
        val signer = Signer(owner)
        val silent = "wss://silent.example"
        val session = ScriptedSession { testScheduler.currentTime }
        session.send(SubscriptionSignal.Event(relay, NostrEvent("ab".repeat(32), owner, 100, 30023,
            listOf(listOf("d", "published")), "本文", "sig"), false))
        session.send(SubscriptionSignal.Eose(relay))
        session.onFinish = mapOf(relay to RelayOutcome.Eose, silent to RelayOutcome.TimedOut)
        val repository = ArticleDraftRepository(signer, { setOf(relay, silent) }, { listOf(relay) },
            openSession = { session }, validate = { true })
        assertEquals(setOf("published"), repository.loadPublishedIdentifiers())
        assertEquals(1_000L, session.finishedAt)
    }
    private suspend fun draftEvent(signer: AccountSigner, d: String, title: String, createdAt: Long): NostrEvent {
        val payload = ArticleDraftPayload(owner, createdAt, tags = listOf(listOf("d", "article-$d"), listOf("title", title)), content = "本文")
        return signer.sign(signer.encryptToSelf(articleJson.encodeToString(payload)), 31234,
            listOf(listOf("d", d), listOf("k", "30023")), createdAt)
    }
    /** 信号を順に流す。[finishPendingRelays]が呼ばれたら[onFinish]で完了する（`NostrRepository`と同じ）。 */
    private class ScriptedSession(private val now: () -> Long) : SubscriptionSession {
        private val channel = kotlinx.coroutines.channels.Channel<SubscriptionSignal>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        var onFinish: Map<String, RelayOutcome> = emptyMap()
        var finishedAt: Long? = null
        override val id = "scripted"
        override val signals = channel.receiveAsFlow()
        fun send(signal: SubscriptionSignal) { channel.trySend(signal) }
        fun complete(outcomes: Map<String, RelayOutcome>, timedOut: Boolean = false) {
            channel.trySend(SubscriptionSignal.FetchCompleted(outcomes, timedOut))
            channel.close()
        }
        override suspend fun finishPendingRelays() { finishedAt = now(); complete(onFinish, timedOut = true) }
        override suspend fun update(filters: List<com.nostr.torinos.model.NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() { channel.close() }
    }
}
