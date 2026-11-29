package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.account.AccountSessionResources
import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** アカウント作成時の空の kind:3 は、再起動を待たずにフォロー更新の元として使える。 */
class FollowRepositoryNewAccountTest {
    @Test
    fun initialFollowListBecomesTheBaseForTheFirstFollow() = runTest {
        val session = AccountSession(
            sessionId = "test",
            pubkey = FakeSigner.pubkey,
            signer = FakeSigner,
            resources = AccountSessionResources(),
        )
        val repository = session.followRepository

        // リレーへ送れなくても（ここではリレー無し）手元の状態は更新する
        repository.initializeNewAccountFollowList()

        val loaded = repository.loadedFollowListEvent
        assertEquals(3, loaded?.kind)
        assertEquals(FakeSigner.pubkey, loaded?.pubkey)
        assertEquals(emptyList(), loaded?.tags)
    }

    private object FakeSigner : AccountSigner {
        override val pubkey: String = "4".repeat(64)
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String): String = plaintext
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String): String = payload
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent(
                id = "5".repeat(64), pubkey = pubkey, createdAt = createdAt ?: 1000L, kind = kind,
                tags = tags, content = content, sig = "6".repeat(128),
            )
    }
}
