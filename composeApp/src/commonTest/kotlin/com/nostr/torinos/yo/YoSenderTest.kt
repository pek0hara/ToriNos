package com.nostr.torinos.yo

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.RelayPublishResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class YoSenderTest {
    private val me = "a".repeat(64)
    private val friend = "b".repeat(64)
    private val profile = NostrEvent("c".repeat(64), friend, 100, 0, emptyList(), "{}", "sig")

    private val signer = object : AccountSigner {
        override val pubkey = me
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = plaintext
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String) = payload
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("d".repeat(64), me, 200, kind, tags, content, "sig")
    }

    @Test
    fun signsAYoToTheLatestProfileAndSendsItToTheGivenRelaysToo() = runTest {
        var sent: Pair<NostrEvent, Set<String>>? = null
        val sender = YoSender(
            signer = signer,
            fetchLatestProfile = { if (it == friend) profile else null },
            relayHint = { if (it == profile.id) "wss://hint.example" else null },
            publish = { event, extra ->
                sent = event to extra
                RelayPublishResult(setOf("wss://mine.example"), emptyMap())
            },
        )
        val result = sender.send(friend, extraRelays = setOf("wss://seen.example"))
        val event = result.getOrThrow()
        assertEquals(7, event.kind)
        assertEquals(YO_CONTENT, event.content)
        assertEquals(yoTags(profile, "wss://hint.example"), event.tags)
        assertEquals(setOf("wss://seen.example"), sent?.second)
    }

    @Test
    fun refusesWithoutTheRecipientsProfile() = runTest {
        var published = false
        val sender = YoSender(signer, fetchLatestProfile = { null }, relayHint = { null }, publish = { _, _ ->
            published = true
            RelayPublishResult(setOf("wss://mine.example"), emptyMap())
        })
        val result = sender.send(friend)
        assertTrue(result.isFailure)
        assertEquals(false, published)
    }

    @Test
    fun refusesAProfileOfSomeoneElse() = runTest {
        val sender = YoSender(signer, fetchLatestProfile = { profile.copy(pubkey = me) }, relayHint = { null }, publish = { _, _ ->
            error("must not publish")
        })
        assertTrue(sender.send(friend).isFailure)
    }

    @Test
    fun failsWhenNoRelayAccepted() = runTest {
        val sender = YoSender(signer, fetchLatestProfile = { profile }, relayHint = { null }, publish = { _, _ ->
            RelayPublishResult(emptySet(), mapOf("wss://mine.example" to "timeout"))
        })
        assertTrue(sender.send(friend).isFailure)
    }

    @Test
    fun failsWithoutASigner() = runTest {
        val sender = YoSender(null, fetchLatestProfile = { profile }, relayHint = { null }, publish = { _, _ -> error("unused") })
        assertTrue(sender.send(friend).isFailure)
    }
}
