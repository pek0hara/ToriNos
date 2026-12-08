package com.nostr.torinos.push

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerException
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PushRegistrarTest {
    private class FakeSigner(override val pubkey: String, var fail: Boolean = false) : AccountSigner {
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?): NostrEvent {
            if (fail) throw SignerException.Timeout()
            return NostrEvent("id", pubkey, createdAt ?: 0, kind, tags, content, "sig")
        }
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = error("unused")
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String) = error("unused")
    }

    private class MemoryStore : PushStateStore {
        var state = PushState()
        override suspend fun load() = state
        override suspend fun save(state: PushState) { this.state = state }
    }

    private class FakeApi : PushApi {
        val calls = mutableListOf<String>()
        val registrations = mutableListOf<PushRegistration>()
        var registerResults = ArrayDeque<PushApiResult>()
        var result: PushApiResult = PushApiResult.Ok

        override suspend fun register(signer: AccountSigner, registration: PushRegistration): PushApiResult {
            signer.sign("", 27235, emptyList())
            calls += "register ${signer.pubkey} ${registration.pushToken}"
            registrations += registration
            return registerResults.removeFirstOrNull() ?: result
        }
        override suspend fun unregister(deviceId: String, pushToken: String): PushApiResult {
            calls += "unregister $deviceId $pushToken"
            return result
        }
        override suspend fun updatePrefs(deviceId: String, pushToken: String, prefs: PushPrefs): PushApiResult {
            calls += "prefs $deviceId $pushToken $prefs"
            return result
        }
        override suspend fun updateToken(deviceId: String, oldToken: String, newToken: String): PushApiResult {
            calls += "token $deviceId $oldToken->$newToken"
            return result
        }
    }

    private val day = 24 * 60 * 60 * 1000L
    private var now = 1_800_000_000_000L
    private var token: String? = "tok-1"
    private var nextId = 0
    private val pauses = mutableListOf<Long>()
    private val store = MemoryStore()
    private val api = FakeApi()
    private val alice = FakeSigner("a".repeat(64))
    private val bob = FakeSigner("b".repeat(64))

    private fun registrar(platform: String? = "android") = PushRegistrar(
        store = store,
        api = api,
        platform = platform,
        currentToken = { token },
        now = { now },
        newDeviceId = { "device-${++nextId}" },
        pause = { pauses += it },
    )

    @Test
    fun enableRegistersWithANewDeviceIdAndRemembersTheToken() = runTest {
        val r = registrar()
        assertEquals(PushEnableResult.Registered, r.enable(alice, "ja-JP"))
        val reg = api.registrations.single()
        assertEquals(PushRegistration("device-1", "android", "tok-1", "ja-JP", PushPrefs()), reg)
        val state = r.state(alice.pubkey)
        assertTrue(state.enabled)
        assertEquals("tok-1", state.registeredToken)
        assertEquals(now, state.registeredAtMillis)
    }

    @Test
    fun enableOnAPlatformWithoutPushChangesNothing() = runTest {
        assertEquals(PushEnableResult.Unavailable, registrar(platform = null).enable(alice, "ja-JP"))
        assertTrue(api.calls.isEmpty())
        assertEquals(false, store.state.accounts[alice.pubkey]?.enabled ?: false)
    }

    @Test
    fun enableBeforeTheTokenArrivesRegistersWhenItDoes() = runTest {
        token = null
        val r = registrar()
        assertEquals(PushEnableResult.Pending, r.enable(alice, "ja-JP"))
        assertTrue(api.calls.isEmpty())
        token = "tok-late"
        r.onToken("tok-late")
        assertEquals(listOf("register ${alice.pubkey} tok-late"), api.calls)
        assertEquals("tok-late", r.state(alice.pubkey).registeredToken)
    }

    @Test
    fun sessionStartRegistersOnlyWhenTheTokenChangedOrAWeekPassed() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        api.calls.clear()

        r.onSessionStarted(alice, "ja-JP")
        now += 6 * day
        r.onSessionStarted(alice, "ja-JP")
        assertTrue(api.calls.isEmpty())

        now += day
        r.onSessionStarted(alice, "ja-JP")
        assertEquals(1, api.calls.size)
    }

    @Test
    fun sessionStartDoesNothingForAnAccountThatNeverTurnedPushOn() = runTest {
        registrar().onSessionStarted(alice, "ja-JP")
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun aReplayedAuthEventIsSignedAgainOnceAfterASecond() = runTest {
        api.registerResults = ArrayDeque(listOf(PushApiResult.Replay, PushApiResult.Ok))
        assertEquals(PushEnableResult.Registered, registrar().enable(alice, "ja-JP"))
        assertEquals(2, api.registrations.size)
        assertTrue(pauses.single() >= 1000)

        api.registerResults = ArrayDeque(listOf(PushApiResult.Replay, PushApiResult.Replay))
        assertEquals(PushEnableResult.Failed, registrar().enable(bob, "ja-JP"))
    }

    @Test
    fun tooManyDevicesTurnsTheSwitchBackOff() = runTest {
        api.result = PushApiResult.TooManyDevices
        val r = registrar()
        assertEquals(PushEnableResult.TooManyDevices, r.enable(alice, "ja-JP"))
        assertEquals(false, r.state(alice.pubkey).enabled)
    }

    @Test
    fun aSignerThatCannotSignLeavesPushOnForTheNextSession() = runTest {
        alice.fail = true
        val r = registrar()
        assertEquals(PushEnableResult.SignerUnavailable, r.enable(alice, "ja-JP"))
        assertTrue(r.state(alice.pubkey).enabled)
        assertNull(r.state(alice.pubkey).registeredToken)

        alice.fail = false
        r.onSessionStarted(alice, "ja-JP")
        assertEquals("tok-1", r.state(alice.pubkey).registeredToken)
    }

    @Test
    fun aNewTokenIsSentForEveryRegisteredAccountWithTheOldTokenAsProof() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        r.enable(bob, "ja-JP")
        api.calls.clear()

        token = "tok-2"
        r.onToken("tok-2")
        assertEquals(setOf("token device-1 tok-1->tok-2", "token device-2 tok-1->tok-2"), api.calls.toSet())
        assertEquals("tok-2", r.state(alice.pubkey).registeredToken)
        assertEquals("tok-2", r.state(bob.pubkey).registeredToken)

        api.calls.clear()
        r.onToken("tok-2")
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun aTokenUpdateTheServerDoesNotKnowFallsBackToRegisteringAgain() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        api.result = PushApiResult.NotFound
        token = "tok-2"
        r.onToken("tok-2")
        assertNull(r.state(alice.pubkey).registeredToken)
    }

    @Test
    fun disableUnregistersAndKeepsTheDeviceIdAndSwitches() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        r.setPrefs(alice.pubkey, PushPrefs(reactions = false))
        r.disable(alice.pubkey)
        assertEquals("unregister device-1 tok-1", api.calls.last())
        val state = r.state(alice.pubkey)
        assertEquals(false, state.enabled)
        assertNull(state.registeredToken)
        assertEquals("device-1", state.deviceId)
        assertEquals(PushPrefs(reactions = false), state.prefs)
    }

    @Test
    fun aFailedUnregisterIsRetriedLaterUntilTheServerAgrees() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        api.result = PushApiResult.Failed("offline")
        r.onAccountRemoved(alice.pubkey)
        assertEquals(null, store.state.accounts[alice.pubkey])
        assertEquals(listOf(PendingUnregister("device-1", "tok-1", now)), store.state.pendingUnregisters)

        r.onSessionStarted(bob, "ja-JP")
        assertEquals(1, store.state.pendingUnregisters.size)

        api.result = PushApiResult.NotFound
        api.calls.clear()
        r.onSessionStarted(bob, "ja-JP")
        assertEquals(listOf("unregister device-1 tok-1"), api.calls)
        assertTrue(store.state.pendingUnregisters.isEmpty())
    }

    @Test
    fun pendingUnregistersAreDroppedAfterThirtyDays() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        api.result = PushApiResult.Failed("offline")
        r.onAccountRemoved(alice.pubkey)
        now += 31 * day
        api.calls.clear()
        r.onSessionStarted(bob, "ja-JP")
        assertTrue(api.calls.isEmpty())
        assertTrue(store.state.pendingUnregisters.isEmpty())
    }

    @Test
    fun switchesAreSentWithTheTokenAndAFailureReRegistersNextSession() = runTest {
        val r = registrar()
        r.enable(alice, "ja-JP")
        r.setPrefs(alice.pubkey, PushPrefs(reposts = false))
        assertEquals("prefs device-1 tok-1 ${PushPrefs(reposts = false)}", api.calls.last())

        api.result = PushApiResult.Failed("offline")
        r.setPrefs(alice.pubkey, PushPrefs(mentions = false))
        api.result = PushApiResult.Ok
        api.registrations.clear()
        r.onSessionStarted(alice, "ja-JP")
        assertEquals(PushPrefs(mentions = false), api.registrations.single().prefs)
    }

    @Test
    fun switchesForAnAccountThatIsNotRegisteredAreOnlySaved() = runTest {
        val r = registrar()
        r.setPrefs(alice.pubkey, PushPrefs(replies = false))
        assertTrue(api.calls.isEmpty())
        assertEquals(PushPrefs(replies = false), r.state(alice.pubkey).prefs)
    }

    @Test
    fun theSavedStateSurvivesEncodingAndGarbageReadsAsEmpty() {
        val state = PushState(
            accounts = mapOf("a" to PushAccountState(true, "d", PushPrefs(reactions = false), "t", 5)),
            pendingUnregisters = listOf(PendingUnregister("d2", "t2", 7)),
        )
        assertEquals(state, PushState.decode(state.encode()))
        assertEquals(PushState(), PushState.decode("not json"))
        assertEquals(PushState(), PushState.decode(null))
    }
}
