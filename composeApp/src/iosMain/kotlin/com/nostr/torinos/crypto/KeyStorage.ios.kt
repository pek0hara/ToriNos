package com.nostr.torinos.crypto

import platform.Foundation.NSUserDefaults

actual object KeyStorage {
    private val store = IosAccountKeyStore(SystemKeychain, NSUserDefaults.standardUserDefaults)

    actual suspend fun savePrivateKey(hexKey: String) = store.savePrivateKey(hexKey)
    actual suspend fun saveAccountSecret(pubkeyHex: String, secret: String) = store.saveAccountSecret(pubkeyHex, secret)
    actual suspend fun loadPrivateKey(): String? = store.loadPrivateKey()
    actual suspend fun loadActiveAccountSecret(): StoredAccountSecret? = store.loadActiveAccountSecret()
    actual suspend fun hasKey(): Boolean = store.hasKey()
    actual suspend fun listAccounts(): List<StoredAccount> = store.listAccounts()
    actual suspend fun switchAccount(pubkeyHex: String) = store.switchAccount(pubkeyHex)
    actual suspend fun logout() = store.logout()
    actual suspend fun deleteAccount(pubkeyHex: String) = store.deleteAccount(pubkeyHex)
    actual suspend fun deleteKey() = store.deleteKey()
}
