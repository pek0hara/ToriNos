package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerMethod
import com.nostr.torinos.model.MediaMetadata
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.withLock

/**
 * 終わったミラーの URL。ハッシュごとに持ち、投稿を送るときに `imeta` の `fallback` へ入れる。
 * まだ終わっていないミラーは待たない。
 */
class MediaMirrorRegistry {
    private val lock = SynchronousLock()
    private val completed = mutableMapOf<String, List<String>>()

    fun record(sha256: String, url: String) {
        lock.withLock {
            val current = completed[sha256].orEmpty()
            if (url !in current) completed[sha256] = current + url
        }
    }

    fun completed(sha256: String): List<String> = lock.withLock { completed[sha256].orEmpty() }

    /** [media] に、終わったミラーの URL を `fallback` として足す。 */
    fun withCompleted(media: MediaMetadata): MediaMetadata {
        val sha = media.sha256 ?: return media
        val extra = completed(sha).filter { it != media.url && it !in media.fallbackUrls }
        return if (extra.isEmpty()) media else media.copy(fallbackUrls = media.fallbackUrls + extra)
    }

    companion object {
        val shared = MediaMirrorRegistry()
    }
}

/** 確認なしで署名できる（秘密鍵・パスキー）。外部署名器では、ミラーのたびに確認が出てしまう。 */
val AccountSigner.signsSilently: Boolean
    get() = method == SignerMethod.PrivateKey || method == SignerMethod.Passkey

/**
 * 設定に従って送り、必要ならミラーを裏で始める。
 * メインで失敗したら予備に送る。それ以外には回さない。
 */
class MediaUploadRunner(
    private val transport: MediaUploadTransport,
    private val config: suspend (pubkey: String) -> UploadServerConfig,
    private val mirrors: MediaMirrorRegistry,
    private val mirrorScope: CoroutineScope,
    private val mirrorTimeoutMillis: Long = 120_000L,
) {
    suspend fun upload(bytes: ByteArray, mimeType: String, signer: AccountSigner): MediaMetadata {
        val current = config(signer.pubkey)
        val available = current.available
        val plan = uploadPlan(available, current.preferences)
        val body = if (mimeType.isJpeg()) sanitizeJpegForUpload(bytes) else bytes
        val failures = mutableListOf<String>()
        for (server in plan) {
            val uploaded = try {
                transport.upload(server, body, mimeType, signer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Web ではブラウザが弾いた通信が Exception ではない例外で届く。
                appLog("[ImageUploader] ${server.host} failed: ${e.message}")
                failures += "${server.host}: ${e.message ?: e::class.simpleName}"
                continue
            }
            val media = uploaded.withLocalDimensions(body)
            appLog("[ImageUploader] uploaded to ${server.host} (${server.type}): ${media.url}")
            startMirrors(media, mirrorTargets(current.blossom, server, current.preferences, signer.signsSilently), signer)
            return media
        }
        error(failures.joinToString("\n"))
    }

    private fun startMirrors(media: MediaMetadata, targets: List<UploadServer>, signer: AccountSigner) {
        val sha = media.sha256 ?: return
        targets.forEach { target ->
            mirrorScope.launch {
                try {
                    val url = withTimeout(mirrorTimeoutMillis) { transport.mirror(target, media, signer) }
                    mirrors.record(sha, url)
                    appLog("[ImageUploader] mirrored to ${target.host}: $url")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    appLog("[ImageUploader] mirror to ${target.host} failed: ${e.message}")
                }
            }
        }
    }
}

private fun String.isJpeg(): Boolean = substringBefore(';').trim().lowercase().let { it == "image/jpeg" || it == "image/jpg" }

private fun MediaMetadata.withLocalDimensions(body: ByteArray): MediaMetadata {
    if (width != null && height != null) return this
    if (mimeType?.startsWith("image/") == false) return this
    val (w, h) = readImageDimensions(body) ?: return this
    return copy(width = w, height = h)
}
