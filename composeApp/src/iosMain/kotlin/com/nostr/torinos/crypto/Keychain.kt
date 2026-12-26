package com.nostr.torinos.crypto

import com.nostr.torinos.crypto.interop.KeychainDeleteData
import com.nostr.torinos.crypto.interop.KeychainReadData
import com.nostr.torinos.crypto.interop.KeychainSaveSynchronizableData
import com.nostr.torinos.util.appLog
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.errSecItemNotFound
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecSuccess

/** Keychain の項目はあるかもしれないが、今は読めない（端末のロック解除前など）。「項目が無い」とは区別する。 */
internal class KeychainUnavailableException(val status: Int) : IllegalStateException("Keychain read failed (OSStatus=$status)")

/** 文字列を置く Keychain。本番は [SystemKeychain]、テストはメモリ上の実装を使う。 */
internal interface Keychain {
    /** 項目が無ければ null。あるかどうか分からない失敗は [KeychainUnavailableException]。 */
    fun read(account: String, synchronizable: Boolean): String?

    /** 同期する項目として保存する。失敗しても、前の値は残る。 */
    fun save(account: String, value: String)
    fun delete(account: String, synchronizable: Boolean)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object SystemKeychain : Keychain {
    private const val SERVICE = "com.nostr.torinos"

    override fun read(account: String, synchronizable: Boolean): String? = memScoped {
        val status = alloc<IntVar>()
        val data = KeychainReadData(SERVICE, account, synchronizable, status.ptr)
        when (status.value) {
            errSecSuccess -> data?.let { NSString.create(data = it, encoding = NSUTF8StringEncoding)?.toString() }
            errSecItemNotFound -> null
            // 署名の無いビルドでは待っても使えないので、項目が無いものとして扱う。
            errSecMissingEntitlement -> {
                appLog("[Keychain] missing entitlement; treating items as absent")
                null
            }
            else -> throw KeychainUnavailableException(status.value)
        }
    }

    override fun save(account: String, value: String) {
        val data = checkNotNull(NSString.create(string = value).dataUsingEncoding(NSUTF8StringEncoding))
        val status = KeychainSaveSynchronizableData(SERVICE, account, data)
        check(status == errSecSuccess) { "Keychain save failed (OSStatus=$status)" }
    }

    override fun delete(account: String, synchronizable: Boolean) {
        KeychainDeleteData(SERVICE, account, includeSynchronizable = true, synchronizable = synchronizable)
    }
}
