package com.nostr.torinos.account

import com.nostr.torinos.crypto.StoredAccount
import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class AccountSessionManagerTest {
    @Test
    fun initializeWithoutAccountCreatesAnonymousSession() = runBlocking {
        val manager = newManager(FakeAccountStorage())

        val result = manager.initialize().getOrThrow()

        assertTrue(result is AccountSessionState.Anonymous)
        assertEquals(null, manager.currentPubkey)
    }

    @Test
    fun switchAccountCreatesNewSession() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A)
        val manager = newManager(storage)
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active

        val second = manager.switchAccount(PUBKEY_B).getOrThrow()

        assertEquals(PUBKEY_B, second.pubkey)
        assertNotEquals(first.session.sessionId, second.sessionId)
        assertEquals(PUBKEY_B, manager.currentPubkey)
        assertTrue(first.session.followRepository !== second.followRepository)
        assertTrue(first.session.muteStore !== second.muteStore)
        assertTrue(first.session.relayStore !== second.relayStore)
        assertTrue(first.session.relayListSynchronizer !== second.relayListSynchronizer)
    }

    @Test
    fun switchingToCurrentAccountIsNoOp() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active

        val second = manager.switchAccount(PUBKEY_A).getOrThrow()

        assertEquals(first.session.sessionId, second.sessionId)
    }

    @Test
    fun switchingLoggedOutAccountLogsInOnlyThatAccount() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, initiallyLoggedOut = setOf(PUBKEY_B))
        val manager = newManager(storage)
        manager.initialize().getOrThrow()

        manager.switchAccount(PUBKEY_B).getOrThrow()

        assertEquals(PUBKEY_B, manager.currentPubkey)
        assertEquals(false, storage.accountsForTest.single { it.pubkeyHex == PUBKEY_B }.isLoggedOut)
        assertEquals(false, storage.accountsForTest.single { it.pubkeyHex == PUBKEY_A }.isLoggedOut)
    }

    @Test
    fun callerCancellationDoesNotLeaveAccountSwitching() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        val childStarted = CompletableDeferred<Unit>()
        val allowSessionClose = CompletableDeferred<Unit>()
        active.session.resources.scope.launch {
            childStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { allowSessionClose.await() }
            }
        }
        childStarted.await()

        val caller = launch { manager.switchAccount(PUBKEY_B) }
        withTimeout(2_000L) {
            manager.state.first { it is AccountSessionState.Switching }
        }

        caller.cancelAndJoin()
        allowSessionClose.complete(Unit)

        val switched = withTimeout(2_000L) {
            manager.state.first { it is AccountSessionState.Active && it.session.pubkey == PUBKEY_B }
        } as AccountSessionState.Active
        assertEquals(PUBKEY_B, switched.session.pubkey)
    }

    @Test
    fun switchingAccountInvalidatesPreviousSigner() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active

        manager.switchAccount(PUBKEY_B).getOrThrow()

        assertFailsWith<IllegalStateException> {
            first.session.signer.encryptToSelf("old session")
        }
        Unit
    }

    @Test
    fun delayedResultFromPreviousAccountCannotRunAfterSwitch() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active
        val oldResult = CompletableDeferred<Unit>()
        val appliedPubkeys = mutableListOf<String>()
        val collector = first.session.resources.scope.launch {
            oldResult.await()
            appliedPubkeys += first.session.pubkey
        }

        val second = manager.switchAccount(PUBKEY_B).getOrThrow()
        oldResult.complete(Unit)
        collector.join()
        second.resources.scope.launch { appliedPubkeys += second.pubkey }.join()

        assertEquals(listOf(PUBKEY_B), appliedPubkeys)
    }

    @Test
    fun failedSwitchCreatesFreshPreviousAccountSession() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, failSwitch = true)
        val manager = newManager(storage)
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active

        val result = manager.switchAccount(PUBKEY_B)

        assertTrue(result.isFailure)
        val restored = manager.state.value as AccountSessionState.Active
        assertNotEquals(first.session.sessionId, restored.session.sessionId)
        assertEquals(PUBKEY_A, restored.session.pubkey)
        assertTrue(first.session.resources.isClosed)
        assertEquals("アカウントを切り替えられませんでした", manager.transitionError.value)
    }

    @Test
    fun failedInitializationAfterStorageSwitchRollsStorageBack() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, failLoadForPubkey = PUBKEY_B)
        val manager = newManager(storage)
        manager.initialize().getOrThrow()

        val result = manager.switchAccount(PUBKEY_B)

        assertTrue(result.isFailure)
        assertEquals(PUBKEY_A, storage.activePubkeyForTest)
        assertEquals(PUBKEY_A, manager.currentPubkey)
    }

    @Test
    fun logoutActivatesRemainingLoggedInAccount() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A)
        val manager = newManager(storage)
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active

        manager.logout().getOrThrow()

        val next = manager.state.value as AccountSessionState.Active
        assertEquals(PUBKEY_B, next.session.pubkey)
        assertEquals(true, storage.accountsForTest.single { it.pubkeyHex == PUBKEY_A }.isLoggedOut)
        assertEquals(false, storage.accountsForTest.single { it.pubkeyHex == PUBKEY_B }.isLoggedOut)
        assertTrue(active.session.resources.isClosed)
    }

    @Test
    fun logoutCreatesAnonymousSessionWhenAllAccountsAreLoggedOut() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, initiallyLoggedOut = setOf(PUBKEY_B))
        val manager = newManager(storage)
        manager.initialize().getOrThrow()

        manager.logout().getOrThrow()

        assertTrue(manager.state.value is AccountSessionState.Anonymous)
        assertTrue(storage.accountsForTest.all { it.isLoggedOut })
    }

    @Test
    fun deletingCurrentAccountActivatesRemainingAccount() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        manager.initialize().getOrThrow()

        val result = manager.deleteCurrentAccount().getOrThrow()

        assertTrue(result is AccountSessionState.Active)
        assertEquals(PUBKEY_B, result.session.pubkey)
    }

    @Test
    fun newAccountIsNotVisibleUntilRelayAndCachePreparationFinishes() = runBlocking {
        val enteredPreparation = CompletableDeferred<Unit>()
        val finishPreparation = CompletableDeferred<Unit>()
        val prepared = mutableListOf<String?>()
        val manager = AccountSessionManager(
            storage = FakeAccountStorage(activePubkey = PUBKEY_A),
            signerFactory = { credentials, lease -> FakeSigner(credentials.pubkey, lease) },
            prepareAccount = { session ->
                if (session?.pubkey == PUBKEY_B) {
                    enteredPreparation.complete(Unit)
                    finishPreparation.await()
                }
                prepared += session?.pubkey
            },
        )
        manager.initialize().getOrThrow()
        val switching = launch { manager.switchAccount(PUBKEY_B).getOrThrow() }
        enteredPreparation.await()
        assertTrue(manager.state.value is AccountSessionState.Switching)
        assertEquals(null, manager.currentPubkey)
        finishPreparation.complete(Unit)
        switching.join()
        assertEquals(listOf<String?>(PUBKEY_A, PUBKEY_B), prepared)
        assertEquals(PUBKEY_B, manager.currentPubkey)
    }

    @Test
    fun failedPreparationRestoresPreviousAccountAndPreparesItsSettingsAgain() = runBlocking {
        val prepared = mutableListOf<String?>()
        val manager = AccountSessionManager(
            storage = FakeAccountStorage(activePubkey = PUBKEY_A),
            signerFactory = { credentials, lease -> FakeSigner(credentials.pubkey, lease) },
            prepareAccount = { session ->
                prepared += session?.pubkey
                if (session?.pubkey == PUBKEY_B) error("relay preparation failed")
            },
        )
        manager.initialize().getOrThrow()
        assertTrue(manager.switchAccount(PUBKEY_B).isFailure)
        assertEquals(PUBKEY_A, manager.currentPubkey)
        assertEquals(listOf<String?>(PUBKEY_A, PUBKEY_B, PUBKEY_A), prepared)
    }

    @Test
    fun closingSessionFlushesLocalChangesBeforeCancellingItsJobs() = runBlocking {
        val resources = AccountSessionResources()
        val childStarted = CompletableDeferred<Unit>()
        val child = resources.scope.launch { childStarted.complete(Unit); awaitCancellation() }
        childStarted.await()
        var flushed = false
        resources.onBeforeClose {
            assertTrue(child.isActive)
            assertTrue(!resources.lease.isActive)
            flushed = true
        }
        resources.close()
        assertTrue(flushed)
        assertTrue(child.isCancelled)
    }

    @Test
    fun failedActiveAndAnonymousPreparationStillEndsInAnonymousState() = runBlocking {
        val manager = AccountSessionManager(
            storage = FakeAccountStorage(activePubkey = PUBKEY_A),
            signerFactory = { credentials, lease -> FakeSigner(credentials.pubkey, lease) },
            prepareAccount = { error("preparation failed") },
            restoreRetryDelaysMs = emptyList(),
        )
        assertTrue(manager.initialize().isFailure)
        assertTrue(manager.state.value is AccountSessionState.Anonymous)
        assertEquals(null, manager.currentPubkey)
    }

    @Test
    fun failedInputSaveKeepsActiveSessionLeaseAndSelection() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        active.session.matometrSelection.start()
        val unregister = active.session.registerInput("unsaved-article") {
            assertTrue(active.session.inputFrozen.value)
            assertEquals(active, manager.state.value)
            error("disk full")
        }
        val result = manager.switchAccount(PUBKEY_B)
        assertTrue(result.isFailure)
        assertEquals(active, manager.state.value)
        assertTrue(active.session.resources.lease.isActive)
        assertTrue(!active.session.inputFrozen.value)
        assertTrue(active.session.matometrSelection.state.value.active)
        assertEquals("still active", active.session.signer.encryptToSelf("still active"))
        unregister()
        manager.switchAccount(PUBKEY_B).getOrThrow()
        Unit
    }

    @Test
    fun deleteAccountNeverPublishesProfileIfInputCannotBeSaved() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        var published = false
        active.session.registerInput("editor") { error("storage failure") }
        assertTrue(manager.deleteCurrentAccount(beforeDelete = { published = true }).isFailure)
        assertTrue(!published)
        assertEquals(active, manager.state.value)
        assertTrue(active.session.resources.lease.isActive)
    }
    @Test
    fun failedProfileDeletionKeepsSessionAndUnfreezesInputs() = runBlocking {
        val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        assertTrue(manager.deleteCurrentAccount(beforeDelete = { error("relay failure") }).isFailure)
        assertEquals(active, manager.state.value)
        assertTrue(!active.session.inputFrozen.value)
        assertTrue(active.session.resources.lease.isActive)
    }
    @Test
    fun logoutAndDeleteWaitForSaveBeforeInvalidatingTheSession() = runBlocking {
        for (delete in listOf(false, true)) {
            val manager = newManager(FakeAccountStorage(activePubkey = PUBKEY_A))
            val active = manager.initialize().getOrThrow() as AccountSessionState.Active
            var flushed = false
            active.session.registerInput("editor") {
                assertTrue(active.session.resources.lease.isActive)
                assertEquals(active, manager.state.value)
                flushed = true
            }
            if (delete) manager.deleteCurrentAccount().getOrThrow() else manager.logout().getOrThrow()
            assertTrue(flushed)
            assertTrue(!active.session.resources.lease.isActive)
        }
    }

    @Test
    fun syncWithStorageEndsSessionLoggedOutInAnotherTab() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, initiallyLoggedOut = setOf(PUBKEY_B))
        val manager = newManager(storage)
        val first = manager.initialize().getOrThrow() as AccountSessionState.Active
        storage.externalLogout()
        val writesBefore = storage.writeCount

        val result = manager.syncWithStorage().getOrThrow()

        assertTrue(result is AccountSessionState.Anonymous)
        assertEquals(null, manager.currentPubkey)
        assertTrue(!first.session.resources.lease.isActive)
        assertFailsWith<IllegalStateException> { first.session.signer.encryptToSelf("old tab") }
        // 同期は読むだけで、保存先を書き換えない。
        assertEquals(writesBefore, storage.writeCount)
    }

    @Test
    fun syncWithStorageFollowsAccountSwitchedInAnotherTab() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A)
        val manager = newManager(storage)
        manager.initialize().getOrThrow()
        storage.externalSwitch(PUBKEY_B)

        manager.syncWithStorage().getOrThrow()

        assertEquals(PUBKEY_B, manager.currentPubkey)
    }

    @Test
    fun syncWithStorageStartsSessionLoggedInFromAnotherTab() = runBlocking {
        val storage = FakeAccountStorage()
        val manager = newManager(storage)
        manager.initialize().getOrThrow()
        storage.externalSwitch(PUBKEY_A)

        manager.syncWithStorage().getOrThrow()

        assertEquals(PUBKEY_A, manager.currentPubkey)
    }

    @Test
    fun syncWithStorageKeepsSessionWhenAccountIsUnchanged() = runBlocking {
        for (initial in listOf(PUBKEY_A, null)) {
            val manager = newManager(FakeAccountStorage(activePubkey = initial))
            val first = manager.initialize().getOrThrow()

            val synced = manager.syncWithStorage().getOrThrow()

            assertTrue(synced === first)
        }
    }

    @Test
    fun syncWithStorageSavesInputsBeforeEndingSession() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A)
        val manager = newManager(storage)
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        var flushed = false
        active.session.registerInput("editor") {
            assertTrue(active.session.resources.lease.isActive)
            flushed = true
        }
        storage.externalLogout()

        manager.syncWithStorage().getOrThrow()

        assertTrue(flushed)
        assertTrue(!active.session.resources.lease.isActive)
    }

    @Test
    fun syncWithStorageEndsSessionEvenIfInputsCannotBeSaved() = runBlocking {
        // 別のタブでログアウト済みなので、保存に失敗してもこのタブで署名を続けさせない。
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, initiallyLoggedOut = setOf(PUBKEY_B))
        val manager = newManager(storage)
        val active = manager.initialize().getOrThrow() as AccountSessionState.Active
        active.session.registerInput("editor") { error("storage failure") }
        storage.externalLogout()

        manager.syncWithStorage()

        assertTrue(manager.state.value is AccountSessionState.Anonymous)
        assertTrue(!active.session.resources.lease.isActive)
    }

    @Test
    fun syncWithStorageFallsBackToAnonymousWithoutWritingWhenNewAccountCannotLoad() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, failLoadForPubkey = PUBKEY_B)
        val manager = newManager(storage)
        manager.initialize().getOrThrow()
        storage.externalSwitch(PUBKEY_B)
        val writesBefore = storage.writeCount

        manager.syncWithStorage()

        assertTrue(manager.state.value is AccountSessionState.Anonymous)
        assertEquals(writesBefore, storage.writeCount)
    }

    @Test
    fun initializeRetriesAfterATemporaryFailure() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, temporaryLoadFailures = 2)
        val manager = newManager(storage, restoreRetryDelaysMs = listOf(1, 1))

        assertTrue(manager.initialize().getOrThrow() is AccountSessionState.Active)
        assertEquals(PUBKEY_A, manager.currentPubkey)
        assertEquals(null, manager.transitionError.value)
        assertEquals(false, manager.restoreFailed.value)
    }

    @Test
    fun accountCanBeRestoredAgainAfterRetriesRunOut() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, temporaryLoadFailures = 2)
        val manager = newManager(storage, restoreRetryDelaysMs = listOf(1))

        assertTrue(manager.initialize().isFailure)
        assertTrue(manager.state.value is AccountSessionState.Anonymous)
        assertTrue(manager.restoreFailed.value)
        assertTrue(manager.transitionError.value != null)

        assertTrue(manager.retryRestore().getOrThrow() is AccountSessionState.Active)
        assertEquals(PUBKEY_A, manager.currentPubkey)
        assertEquals(false, manager.restoreFailed.value)
        assertEquals(null, manager.transitionError.value)
        assertEquals(0, storage.writeCount)
    }

    @Test
    fun failedLoginAfterFailedRestoreDoesNotLogOutTheStoredAccount() = runBlocking {
        val storage = FakeAccountStorage(activePubkey = PUBKEY_A, temporaryLoadFailures = 2)
        val manager = newManager(storage, restoreRetryDelaysMs = emptyList())
        manager.initialize()

        assertTrue(manager.activateCurrentAccount(PUBKEY_A).isFailure)
        assertTrue(storage.accountsForTest.none { it.isLoggedOut })
        assertTrue(manager.retryRestore().getOrThrow() is AccountSessionState.Active)
    }

    @Test
    fun cancellingTheCallerDoesNotTurnTheRestoreIntoAnAnonymousSession() = runBlocking {
        // 起動中に画面が作り直されると、initialize を呼んだ側だけがキャンセルされる。
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val manager = AccountSessionManager(
            storage = FakeAccountStorage(activePubkey = PUBKEY_A),
            signerFactory = { credentials, lease -> FakeSigner(credentials.pubkey, lease) },
            prepareAccount = {
                started.complete(Unit)
                proceed.await()
            },
        )
        val caller = launch { manager.initialize() }
        started.await()
        caller.cancelAndJoin()
        proceed.complete(Unit)

        val restored = withTimeout(5_000) { manager.state.first { it !is AccountSessionState.Loading } }
        assertTrue(restored is AccountSessionState.Active)
        assertEquals(null, manager.transitionError.value)
    }

    @Test
    fun slowPreparationContinuesInsteadOfFailing() = runBlocking {
        continueAfterTimeout(10, "test") { awaitCancellation() }
        assertFailsWith<IllegalStateException> { continueAfterTimeout(1_000, "test") { error("real failure") } }
        Unit
    }

    private class FakeAccountStorage(
        activePubkey: String? = null,
        private val failSwitch: Boolean = false,
        private val failLoadForPubkey: String? = null,
        initiallyLoggedOut: Set<String> = emptySet(),
        private var temporaryLoadFailures: Int = 0,
    ) : AccountStorage {
        private val accounts = linkedMapOf(
            PUBKEY_A to PRIVATE_KEY_A,
            PUBKEY_B to PRIVATE_KEY_B,
        )
        private var activePubkey = activePubkey
        private val loggedOutPubkeys = initiallyLoggedOut.toMutableSet()
        val activePubkeyForTest: String?
            get() = activePubkey

        /** このマネージャーを通した書き込みの回数。 */
        var writeCount = 0
            private set

        /** 別のタブでのログアウト。このマネージャーを通さずに保存先を書き換える。 */
        fun externalLogout() {
            activePubkey?.let { loggedOutPubkeys += it }
            activePubkey = accounts.keys.firstOrNull { it !in loggedOutPubkeys }
        }

        /** 別のタブでの切り替え・ログイン。 */
        fun externalSwitch(pubkey: String) {
            activePubkey = pubkey
            loggedOutPubkeys -= pubkey
        }

        override suspend fun loadActiveCredentials(): AccountCredentials? {
            if (temporaryLoadFailures > 0) {
                temporaryLoadFailures--
                error("temporarily unavailable")
            }
            val pubkey = activePubkey ?: return null
            if (pubkey in loggedOutPubkeys) return null
            if (pubkey == failLoadForPubkey) error("load failed")
            return AccountCredentials(pubkey, accounts.getValue(pubkey))
        }

        override suspend fun listAccounts(): List<StoredAccount> =
            accounts.keys.map {
                StoredAccount(pubkeyHex = it, npub = it, isLoggedOut = it in loggedOutPubkeys)
            }

        val accountsForTest: List<StoredAccount>
            get() = accounts.keys.map {
                StoredAccount(pubkeyHex = it, npub = it, isLoggedOut = it in loggedOutPubkeys)
            }

        override suspend fun switchAccount(pubkey: String) {
            writeCount++
            if (failSwitch) error("switch failed")
            check(pubkey in accounts)
            activePubkey = pubkey
            loggedOutPubkeys -= pubkey
        }

        override suspend fun logout() {
            writeCount++
            activePubkey?.let { loggedOutPubkeys += it }
            activePubkey = accounts.keys.firstOrNull { it !in loggedOutPubkeys }
        }

        override suspend fun deleteActiveAccount() {
            writeCount++
            activePubkey?.let(accounts::remove)
            loggedOutPubkeys.retainAll(accounts.keys)
            activePubkey = accounts.keys.firstOrNull { it !in loggedOutPubkeys }
        }
    }

    private fun newManager(
        storage: AccountStorage,
        restoreRetryDelaysMs: List<Long> = emptyList(),
    ): AccountSessionManager =
        AccountSessionManager(
            storage = storage,
            signerFactory = { credentials, lease -> FakeSigner(credentials.pubkey, lease) },
            prepareAccount = {},
            restoreRetryDelaysMs = restoreRetryDelaysMs,
        )

    private class FakeSigner(
        override val pubkey: String,
        private val lease: AccountSessionLease,
    ) : AccountSigner {
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String): String = plaintext.also { lease.ensureActive() }

        override suspend fun nip44Decrypt(content: String, peerPubkey: String): String = content.also { lease.ensureActive() }

        override suspend fun sign(
            content: String,
            kind: Int,
            tags: List<List<String>>,
            createdAt: Long?,
        ): NostrEvent = error("not used")
    }

    private companion object {
        const val PUBKEY_A = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val PUBKEY_B = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val PRIVATE_KEY_A = "0000000000000000000000000000000000000000000000000000000000000001"
        const val PRIVATE_KEY_B = "0000000000000000000000000000000000000000000000000000000000000002"
    }
}
