package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.MediaMetadata
import com.nostr.torinos.model.parseNip94Entries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

private val json = Json { ignoreUnknownKeys = true }

/**
 * 画像のアップロード。送り先は設定（[UploadServerRepository]）で決まり、何も設定していなければ nostr.build。
 * Buzz の添付はこれを通らず、コミュニティの Blossom に送る。
 */
object ImageUploader {
    private val mirrorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val runner = MediaUploadRunner(
        transport = HttpMediaUploadTransport,
        config = { pubkey -> UploadServerRepository.shared.current(pubkey) },
        mirrors = MediaMirrorRegistry.shared,
        mirrorScope = mirrorScope,
    )

    suspend fun upload(bytes: ByteArray, mimeType: String, signer: AccountSigner?): Result<String> =
        uploadMedia(bytes, mimeType, signer).map { it.url }

    suspend fun uploadMedia(
        bytes: ByteArray,
        mimeType: String,
        signer: AccountSigner?,
    ): Result<MediaMetadata> {
        val activeSigner = signer ?: return Result.failure(IllegalStateException("秘密鍵が設定されていません"))
        return try {
            Result.success(runner.upload(bytes, mimeType, activeSigner))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    internal fun parseMediaMetadata(body: String, fallbackMimeType: String? = null): MediaMetadata? {
        val root = try {
            json.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            return null
        }

        // NIP-96: nip94_event.tags に ["url", "..."]
        val nip94Entries = (root["nip94_event"] as? JsonObject)
            ?.let { it["tags"] as? JsonArray }
            ?.mapNotNull { tag ->
                val arr = tag as? JsonArray ?: return@mapNotNull null
                val key = (arr.getOrNull(0) as? JsonPrimitive)?.content ?: return@mapNotNull null
                val value = (arr.getOrNull(1) as? JsonPrimitive)?.content ?: return@mapNotNull null
                "$key $value"
            }
        nip94Entries?.let(::parseNip94Entries)?.let { metadata ->
            return if (metadata.mimeType == null && fallbackMimeType != null) {
                metadata.copy(mimeType = fallbackMimeType.lowercase())
            } else {
                metadata
            }
        }

        // data[0].url
        ((root["data"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.let { it["url"] as? JsonPrimitive }
            ?.content?.takeIf { it.isNotBlank() }
            ?.let { return MediaMetadata(url = it, mimeType = fallbackMimeType?.lowercase()) }

        // トップレベル url
        (root["url"] as? JsonPrimitive)?.content
            ?.takeIf { it.isNotBlank() }
            ?.let { return MediaMetadata(url = it, mimeType = fallbackMimeType?.lowercase()) }

        return null
    }
}
