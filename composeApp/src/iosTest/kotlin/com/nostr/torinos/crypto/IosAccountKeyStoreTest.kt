package com.nostr.torinos.crypto

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.Foundation.NSUserDefaults

class IosAccountKeyStoreTest {
    private val suite = "torinos-key-store-test"
    private val defaults = NSUserDefaults(suiteName = suite)
    private val keychain = FakeKeychain()
    private val store = IosAccountKeyStore(keychain, defaults)

    init {
        defaults.removePersistentDomainForName(suite)
    }

    @AfterTest
    fun cleanUp() {
        defaults.removePersistentDomainForName(suite)
    }

    @Test
    fun loadingDoesNotWriteToTheKeychain() {
        store.savePrivateKey(KEY_A)
        keychain.saveCount = 0
        keychain.failSave = true

        assertEquals(StoredAccountSecret(PUBKEY_A, KEY_A), store.loadActiveAccountSecret())
        assertEquals(0, keychain.saveCount)
    }

    @Test
    fun unreadableKeyIsAnErrorAndNotAMissingAccount() {
        store.savePrivateKey(KEY_A)
        keychain.unreadable = { true }
        assertFailsWith<KeychainUnavailableException> { store.loadActiveAccountSecret() }

        keychain.unreadable = { false }
        assertEquals(PUBKEY_A, store.loadActiveAccountSecret()?.pubkeyHex)
    }

    @Test
    fun unreadableKeychainWithoutLocalAccountsIsAnError() {
        keychain.unreadable = { true }
        assertFailsWith<KeychainUnavailableException> { store.loadActiveAccountSecret() }
        assertEquals(emptyList(), store.listAccounts())
    }

    @Test
    fun noAccountIsNotAnError() {
        assertNull(store.loadActiveAccountSecret())
    }

    @Test
    fun unreadableIndexDoesNotBlockTheAccountOnThisDevice() {
        store.savePrivateKey(KEY_A)
        keychain.unreadable = { it == "accounts_index" }
        assertEquals(PUBKEY_A, store.loadActiveAccountSecret()?.pubkeyHex)
    }

    @Test
    fun listingKeepsAccountsWhoseKeysCannotBeReadNow() {
        store.savePrivateKey(KEY_A)
        store.savePrivateKey(KEY_B)
        keychain.unreadable = { it.startsWith("private_key") }
        assertEquals(setOf(PUBKEY_A, PUBKEY_B), store.listAccounts().map { it.pubkeyHex }.toSet())

        keychain.unreadable = { false }
        assertEquals(setOf(PUBKEY_A, PUBKEY_B), store.listAccounts().map { it.pubkeyHex }.toSet())
        assertEquals(PUBKEY_B, store.loadActiveAccountSecret()?.pubkeyHex)
    }

    @Test
    fun listingStillDropsAccountsWithoutAKey() {
        store.savePrivateKey(KEY_A)
        store.savePrivateKey(KEY_B)
        keychain.delete("private_key_$PUBKEY_B", synchronizable = true)

        assertEquals(listOf(PUBKEY_A), store.listAccounts().map { it.pubkeyHex })
        assertEquals(PUBKEY_A, store.loadActiveAccountSecret()?.pubkeyHex)
    }

    @Test
    fun savingIsRefusedWhileTheIndexCannotBeRead() {
        store.savePrivateKey(KEY_A)
        keychain.unreadable = { it == "accounts_index" }
        assertFailsWith<KeychainUnavailableException> { store.savePrivateKey(KEY_B) }
        keychain.unreadable = { false }
        assertEquals(listOf(PUBKEY_A), store.listAccounts().map { it.pubkeyHex })
    }

    @Test
    fun accountFromAnotherDeviceBecomesActiveHere() {
        store.savePrivateKey(KEY_A)
        defaults.removePersistentDomainForName(suite)

        assertTrue(store.hasKey())
        assertEquals(PUBKEY_A, store.listAccounts().single().pubkeyHex)
    }

    private class FakeKeychain : Keychain {
        private val items = mutableMapOf<Pair<String, Boolean>, String>()
        var unreadable: (String) -> Boolean = { false }
        var failSave = false
        var saveCount = 0

        override fun read(account: String, synchronizable: Boolean): String? {
            if (unreadable(account)) throw KeychainUnavailableException(-25308)
            return items[account to synchronizable]
        }

        override fun save(account: String, value: String) {
            saveCount++
            check(!failSave) { "save failed" }
            items[account to true] = value
            items.remove(account to false)
        }

        override fun delete(account: String, synchronizable: Boolean) {
            items.remove(account to synchronizable)
        }
    }

    private companion object {
        const val PUBKEY_A = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val PUBKEY_B = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val KEY_A = "0000000000000000000000000000000000000000000000000000000000000001"
        const val KEY_B = "0000000000000000000000000000000000000000000000000000000000000002"
    }
}
