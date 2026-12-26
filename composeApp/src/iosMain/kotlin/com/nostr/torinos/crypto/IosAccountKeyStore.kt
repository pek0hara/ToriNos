package com.nostr.torinos.crypto

import com.nostr.torinos.account.AccountSecretCodec
import com.nostr.torinos.account.SignerMethod
import com.nostr.torinos.util.logException
import platform.Foundation.NSUserDefaults

private const val KEYCHAIN_ACCOUNT = "private_key"
private const val KEYCHAIN_ACCOUNTS_INDEX_ACCOUNT = "accounts_index"
private const val LEGACY_DEFAULTS_KEY = "torinos_private_key"
private const val ACCOUNTS_DEFAULTS_KEY = "torinos_accounts"
private const val ACTIVE_ACCOUNT_DEFAULTS_KEY = "torinos_active_account"
private const val LOGGED_OUT_DEFAULTS_KEY = "torinos_logged_out"
private const val LOGGED_OUT_ACCOUNTS_DEFAULTS_KEY = "torinos_logged_out_accounts"

private fun keychainAccount(pubkeyHex: String): String = "private_key_$pubkeyHex"

/**
 * 秘密鍵を Keychain に、アカウントの一覧・アクティブ・ログアウト済みを端末の設定に置く。
 * 一覧は、ほかの端末で追加したアカウントが分かるよう iCloud Keychain にも置く。
 */
internal class IosAccountKeyStore(
    private val keychain: Keychain,
    private val defaults: NSUserDefaults,
) {
    fun savePrivateKey(hexKey: String) {
        val normalized = normalizePrivateKey(hexKey)
        saveAccountSecret(derivePublicKey(normalized.fromHex()).toHex(), normalized)
    }

    fun saveAccountSecret(pubkeyHex: String, secret: String) {
        val normalized = checkNotNull(AccountSecretCodec.normalizeStored(pubkeyHex, secret)) {
            "保存する値がアカウントと一致しません"
        }
        // 一覧を読めないまま書くと、ほかの端末のアカウントを一覧から落とす。先に読めることを確かめる。
        val accounts = readAllAccountPubkeys(defaults).filterNot { it == pubkeyHex } + pubkeyHex
        keychain.save(keychainAccount(pubkeyHex), normalized)
        writeAccountPubkeys(defaults, accounts)
        writeSyncedAccountPubkeys(accounts)
        defaults.setObject(pubkeyHex, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
        writeLoggedOutPubkeys(defaults, readLoggedOutPubkeys(defaults, accounts) - pubkeyHex)
        defaults.synchronize()
    }

    fun loadPrivateKey(): String? = privateKeyOrNull(loadActiveAccountSecret())

    /**
     * アクティブなアカウントの保存値。保存先に無ければ null、今は読めないだけなら [KeychainUnavailableException]。
     * 読めた鍵は保存し直さない（保存の失敗で復元に失敗したり、鍵を失ったりしないため）。
     */
    fun loadActiveAccountSecret(): StoredAccountSecret? {
        migrateLegacyKeyIfNeeded()
        val accounts = readKnownAccountPubkeys()
        val loggedOut = readLoggedOutPubkeys(defaults, accounts)
        val storedActive = defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        val activePubkey = storedActive?.takeIf { it !in loggedOut }
            ?: accounts.firstOrNull { it !in loggedOut }
            ?: return null
        val secret = storedSecret(activePubkey) ?: return null
        // 端末の設定だけをそろえる（iCloud で届いたアカウントを、この端末のアクティブとして覚える）。
        if (storedActive != activePubkey) defaults.setObject(activePubkey, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
        if (accounts != readAccountPubkeys(defaults)) writeAccountPubkeys(defaults, accounts)
        return StoredAccountSecret(activePubkey, secret)
    }

    fun hasKey(): Boolean = loadActiveAccountSecret() != null

    fun listAccounts(): List<StoredAccount> {
        try {
            migrateLegacyKeyIfNeeded()
        } catch (e: KeychainUnavailableException) {
            logException("KeyStorage", e, "Failed to check the legacy key")
        }
        val accounts = try {
            readKnownAccountPubkeys()
        } catch (e: KeychainUnavailableException) {
            logException("KeyStorage", e, "Failed to read the account index")
            return emptyList()
        }
        var loggedOut = readLoggedOutPubkeys(defaults, accounts)
        // 鍵が無い・壊れているアカウントだけを一覧から外す。今は読めないだけのアカウントは残す。
        val methods = accounts.associateWith { pubkeyHex ->
            try {
                storedSecret(pubkeyHex)?.let { storedSecretMethod(pubkeyHex, it) ?: SignerMethod.PrivateKey }
            } catch (e: KeychainUnavailableException) {
                logException("KeyStorage", e, "Keeping an account whose key cannot be read now")
                SignerMethod.PrivateKey
            }
        }
        val validAccounts = accounts.filter { methods[it] != null }
        if (validAccounts != accounts) {
            writeAccountPubkeys(defaults, validAccounts)
            runCatching {
                // 読めなかった一覧を、この端末の分だけで上書きしない。
                writeSyncedAccountPubkeys(readSyncedAccountPubkeys().filter { it !in accounts || it in validAccounts })
            }
                .onFailure { e ->
                    logException("KeyStorage", e, "Failed to clean stale synced account index")
                }
            loggedOut = loggedOut.intersect(validAccounts.toSet())
            writeLoggedOutPubkeys(defaults, loggedOut)
            val activePubkey = defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
            if (activePubkey !in validAccounts) {
                validAccounts.firstOrNull { it !in loggedOut }?.let {
                    defaults.setObject(it, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
                } ?: defaults.removeObjectForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
            }
            defaults.synchronize()
        }
        val activePubkey = defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        return validAccounts
            .map {
                StoredAccount(
                    pubkeyHex = it,
                    npub = hexToNpub(it),
                    isLoggedOut = it in loggedOut,
                    method = methods.getValue(it) ?: SignerMethod.PrivateKey,
                )
            }
            .sortedBy { if (it.pubkeyHex == activePubkey) 0 else 1 }
    }

    fun switchAccount(pubkeyHex: String) {
        check(pubkeyHex in readAllAccountPubkeys(defaults)) { "アカウントが保存されていません" }
        defaults.setObject(pubkeyHex, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
        val accounts = readAllAccountPubkeys(defaults)
        writeLoggedOutPubkeys(defaults, readLoggedOutPubkeys(defaults, accounts) - pubkeyHex)
        defaults.synchronize()
    }

    fun logout() {
        migrateLegacyKeyIfNeeded()
        val accounts = readAllAccountPubkeys(defaults)
        val activePubkey = defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        val loggedOut = readLoggedOutPubkeys(defaults, accounts) + listOfNotNull(activePubkey)
        writeLoggedOutPubkeys(defaults, loggedOut)
        accounts.firstOrNull { it !in loggedOut }?.let {
            defaults.setObject(it, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
        } ?: defaults.removeObjectForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        defaults.synchronize()
    }

    fun deleteAccount(pubkeyHex: String) {
        migrateLegacyKeyIfNeeded()
        val accounts = readAllAccountPubkeys(defaults)
        check(pubkeyHex in accounts) { "削除するアカウントが保存されていません" }
        val loggedOut = readLoggedOutPubkeys(defaults, accounts)
        check(pubkeyHex in loggedOut) { "ログアウトしていないアカウントは削除できません" }

        deleteKeychainEntries(keychainAccount(pubkeyHex))

        val remaining = accounts.filterNot { it == pubkeyHex }
        val remainingLoggedOut = loggedOut - pubkeyHex
        writeAccountPubkeys(defaults, remaining)
        writeSyncedAccountPubkeys(remaining)
        if (defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY) == pubkeyHex) {
            remaining.firstOrNull { it !in remainingLoggedOut }?.let {
                defaults.setObject(it, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
            } ?: defaults.removeObjectForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        }
        writeLoggedOutPubkeys(defaults, remainingLoggedOut)
        defaults.synchronize()
    }

    fun deleteKey() {
        migrateLegacyKeyIfNeeded()
        val activePubkey = defaults.stringForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
        if (activePubkey != null) {
            val accounts = readAllAccountPubkeys(defaults)
            val loggedOut = readLoggedOutPubkeys(defaults, accounts) - listOfNotNull(activePubkey)
            deleteKeychainEntries(keychainAccount(activePubkey))
            val remaining = accounts.filterNot { it == activePubkey }
            writeAccountPubkeys(defaults, remaining)
            runCatching { writeSyncedAccountPubkeys(remaining) }
                .onFailure { e ->
                    logException("KeyStorage", e, "Failed to update synced account index while deleting key")
                }
            if (remaining.isEmpty()) {
                defaults.removeObjectForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
            } else {
                remaining.firstOrNull { it !in loggedOut }?.let {
                    defaults.setObject(it, forKey = ACTIVE_ACCOUNT_DEFAULTS_KEY)
                } ?: defaults.removeObjectForKey(ACTIVE_ACCOUNT_DEFAULTS_KEY)
            }
            writeLoggedOutPubkeys(defaults, loggedOut)
        }
        defaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
        defaults.synchronize()
    }

    private fun migrateLegacyKeyIfNeeded() {
        if (readKnownAccountPubkeys().isNotEmpty()) return

        // Migrate from NSUserDefaults if a legacy key exists.
        val legacy = defaults.stringForKey(LEGACY_DEFAULTS_KEY)
        if (legacy != null) {
            savePrivateKey(legacy)
            defaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
            defaults.synchronize()
            deleteKeychainEntries(KEYCHAIN_ACCOUNT)
            return
        }

        loadLegacyPrivateKey(synchronizable = false)?.let {
            savePrivateKey(it)
            deleteKeychainEntries(KEYCHAIN_ACCOUNT)
            return
        }

        val synchronizedKey = loadLegacyPrivateKey(synchronizable = true)
        if (synchronizedKey != null) {
            savePrivateKey(synchronizedKey)
            deleteKeychainEntries(KEYCHAIN_ACCOUNT)
            return
        }
    }

    private fun deleteKeychainEntries(account: String) {
        keychain.delete(account, synchronizable = false)
        keychain.delete(account, synchronizable = true)
    }

    private fun readAccountPubkeys(defaults: NSUserDefaults): List<String> =
        defaults.stringForKey(ACCOUNTS_DEFAULTS_KEY)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            .orEmpty()

    private fun readSyncedAccountPubkeys(): List<String> =
        keychain.read(KEYCHAIN_ACCOUNTS_INDEX_ACCOUNT, synchronizable = true)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            .orEmpty()

    private fun readAllAccountPubkeys(defaults: NSUserDefaults): List<String> =
        (readAccountPubkeys(defaults) + readSyncedAccountPubkeys()).distinct()

    private fun readLoggedOutPubkeys(defaults: NSUserDefaults, accounts: List<String>): Set<String> {
        val stored = defaults.stringForKey(LOGGED_OUT_ACCOUNTS_DEFAULTS_KEY)
        if (stored != null) {
            return stored.split(",").map { it.trim() }.filterTo(linkedSetOf()) { it.isNotBlank() }
        }
        return if (defaults.boolForKey(LOGGED_OUT_DEFAULTS_KEY)) accounts.toSet() else emptySet()
    }

    private fun writeLoggedOutPubkeys(defaults: NSUserDefaults, pubkeys: Set<String>) {
        if (pubkeys.isEmpty()) defaults.removeObjectForKey(LOGGED_OUT_ACCOUNTS_DEFAULTS_KEY)
        else defaults.setObject(pubkeys.joinToString(","), forKey = LOGGED_OUT_ACCOUNTS_DEFAULTS_KEY)
        defaults.removeObjectForKey(LOGGED_OUT_DEFAULTS_KEY)
    }

    private fun writeSyncedAccountPubkeys(pubkeys: List<String>) {
        val normalizedPubkeys = pubkeys.distinct()
        if (normalizedPubkeys.isEmpty()) {
            deleteKeychainEntries(KEYCHAIN_ACCOUNTS_INDEX_ACCOUNT)
        } else {
            keychain.save(KEYCHAIN_ACCOUNTS_INDEX_ACCOUNT, normalizedPubkeys.joinToString(","))
        }
    }

    /**
     * 分かっているアカウント。iCloud の一覧を読めなくても、この端末の一覧があればそれで進める。
     * どちらからも分からないときは「アカウントなし」と区別するため例外にする。
     */
    private fun readKnownAccountPubkeys(): List<String> {
        val local = readAccountPubkeys(defaults)
        val synced = try {
            readSyncedAccountPubkeys()
        } catch (e: KeychainUnavailableException) {
            if (local.isEmpty()) throw e
            logException("KeyStorage", e, "Using only the account index on this device")
            emptyList()
        }
        return (local + synced).distinct()
    }

    /** アカウントの保存値。無い・壊れているなら null、今は読めないなら [KeychainUnavailableException]。 */
    private fun storedSecret(pubkeyHex: String): String? =
        loadAccountSecret(pubkeyHex, synchronizable = false) ?: loadAccountSecret(pubkeyHex, synchronizable = true)

    /** 保存値がそのアカウントの値として有効なら、正規化して返す。 */
    private fun loadAccountSecret(pubkeyHex: String, synchronizable: Boolean): String? =
        keychain.read(keychainAccount(pubkeyHex), synchronizable)
            ?.let { AccountSecretCodec.normalizeStored(pubkeyHex, it) }

    /** アカウントを1つしか持てなかった頃の鍵。 */
    private fun loadLegacyPrivateKey(synchronizable: Boolean): String? {
        val stored = keychain.read(KEYCHAIN_ACCOUNT, synchronizable) ?: return null
        return runCatching {
            normalizePrivateKey(stored).also { derivePublicKey(it.fromHex()) }
        }.getOrElse { e ->
            logException("KeyStorage", e, "Legacy key exists but is corrupt (synchronizable=$synchronizable)")
            null
        }
    }

    private fun writeAccountPubkeys(defaults: NSUserDefaults, pubkeys: List<String>) {
        if (pubkeys.isEmpty()) {
            defaults.removeObjectForKey(ACCOUNTS_DEFAULTS_KEY)
        } else {
            defaults.setObject(pubkeys.distinct().joinToString(","), forKey = ACCOUNTS_DEFAULTS_KEY)
        }
    }
}
