package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.chat.BLOSSOM_AUTH_KIND
import com.nostr.torinos.chat.blossomUploadTags
import com.nostr.torinos.chat.nostrAuthorizationHeader
import com.nostr.torinos.crypto.sha256
import com.nostr.torinos.crypto.toHex
import com.nostr.torinos.model.MediaMetadata
import com.nostr.torinos.model.parseNip94Entries
import com.nostr.torinos.util.networkTraceLog
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Clock

/** アップロード先との通信。テストでは偽物に差し替える。 */
interface MediaUploadTransport {
    /** [server] に送り、その応答から作った情報を返す。失敗は例外。 */
    suspend fun upload(server: UploadServer, bytes: ByteArray, mimeType: String, signer: AccountSigner): MediaMetadata

    /** Blossom の [server] に、[source] を取りに来てもらう（BUD-04）。コピー先の URL を返す。 */
    suspend fun mirror(server: UploadServer, source: MediaMetadata, signer: AccountSigner): String

    /** 入力された URL のサーバーの種類を調べる。 */
    suspend fun detect(url: String): UploadServerDetection
}

/** サーバーの種類を調べた結果。 */
sealed interface UploadServerDetection {
    data class Found(val type: UploadServerType) : UploadServerDetection

    /** 応答はあったが、Blossom でも NIP-96 でもない。 */
    data object NotUploadServer : UploadServerDetection

    /**
     * 応答を読めなかった。ブラウザでは、エラーの応答に CORS のヘッダーを付けないサーバー
     * （blossom.primal.net の 401 など）を確かめられない。
     */
    data object Unreachable : UploadServerDetection
}

/** nostr.build の今までの送り先。nip96.json を見ずにこれを使う（動いている送り先を変えない）。 */
internal const val NOSTR_BUILD_UPLOAD_URL = "https://nostr.build/api/v2/upload/files"

private val uploadJson = Json { ignoreUnknownKeys = true }

/** Blossom の応答（BUD-02 の BlobDescriptor）。 */
internal data class BlossomBlobDescriptor(
    val url: String,
    val sha256: String,
    val size: Long?,
    val type: String?,
    val dim: String?,
    /** BUD-08 の `nip94`。blurhash・サムネイル・予備の URL を持つことがある（blossom.band）。 */
    val nip94: MediaMetadata? = null,
)

/**
 * Blossom の応答を読む。[expectedSha256] と違うハッシュや、`https://` でない URL は受け付けない
 * （送ったものと違うファイルを投稿に載せないため）。
 */
internal fun parseBlossomBlobDescriptor(body: String, expectedSha256: String): BlossomBlobDescriptor? = runCatching {
    val obj = uploadJson.parseToJsonElement(body).jsonObject
    fun text(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val url = text("url")?.takeIf { it.startsWith("https://") } ?: return null
    val sha = text("sha256")?.lowercase() ?: return null
    if (sha != expectedSha256.lowercase()) return null
    val nip94Tags = (obj["nip94"] as? JsonArray)?.mapNotNull { it as? JsonArray }.orEmpty()
    val nip94Dim = nip94Tags
        .firstOrNull { (it.getOrNull(0) as? JsonPrimitive)?.content == "dim" }
        ?.let { (it.getOrNull(1) as? JsonPrimitive)?.content }
    val nip94 = nip94Tags
        .mapNotNull { tag ->
            val key = (tag.getOrNull(0) as? JsonPrimitive)?.content ?: return@mapNotNull null
            val value = (tag.getOrNull(1) as? JsonPrimitive)?.content ?: return@mapNotNull null
            "$key $value"
        }
        .takeIf { it.isNotEmpty() }
        ?.let { parseNip94Entries(listOf("url $url") + it.filterNot { e -> e.startsWith("url ") }) }
    BlossomBlobDescriptor(
        url = url,
        sha256 = sha,
        size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull(),
        type = text("type"),
        dim = text("dim") ?: nip94Dim,
        nip94 = nip94,
    )
}.getOrNull()

/**
 * 見た目が同じ画像がすでにあると、409 とそのハッシュ（`X-Identical-Media`）を返すサーバーがある（nostr.download）。
 * 同じ画像を2回投稿するのはよくあるので、そのときはすでにある方を使う。Blossom はハッシュの URL で読める。
 */
internal fun identicalMediaOnServer(
    server: UploadServer,
    status: Int,
    identicalHash: String?,
    mimeType: String,
): MediaMetadata? {
    if (status != 409) return null
    val hash = identicalHash?.trim()?.lowercase()?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        ?: return null
    return MediaMetadata(url = "${server.url}/$hash", mimeType = mimeType.lowercase(), sha256 = hash)
}

internal fun BlossomBlobDescriptor.toMediaMetadata(fallbackMimeType: String): MediaMetadata {
    val (w, h) = dim?.split('x')?.takeIf { it.size == 2 }?.let { it[0].toIntOrNull() to it[1].toIntOrNull() } ?: (null to null)
    val extra = nip94
    return MediaMetadata(
        url = url,
        mimeType = (type ?: fallbackMimeType).lowercase(),
        sha256 = sha256,
        sizeBytes = size,
        width = w?.takeIf { h != null },
        height = h?.takeIf { w != null },
        blurhash = extra?.blurhash,
        thumbnailUrl = extra?.thumbnailUrl?.takeIf { it.startsWith("https://") },
        fallbackUrls = extra?.fallbackUrls.orEmpty().filter { it.startsWith("https://") && it != url },
    )
}

private val imageExtensionTypes = mapOf(
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "png" to "image/png",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "avif" to "image/avif",
)

/**
 * サーバーが画像を別の形式に変えたのに、`m` と `x` を元のファイルのまま返すことがある
 * （やぶみは JPEG を WebP にして、`m` は image/jpeg、`x` は元の JPEG のハッシュを返す）。
 * URL の拡張子と `m` が食い違うときは、`m` を拡張子に合わせ、変換後の中身と合わない `x` は外す。
 */
internal fun MediaMetadata.correctedForConvertedFile(): MediaMetadata {
    val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
    val byExtension = imageExtensionTypes[ext] ?: return this
    val declared = mimeType?.lowercase() ?: return copy(mimeType = byExtension)
    if (!declared.startsWith("image/") || imageExtensionTypes.values.none { it == declared }) return this
    if (declared == byExtension) return this
    return copy(mimeType = byExtension, sha256 = null)
}

/** nip96.json の `api_url`。なければ、委ねた先（`delegated_to_url`）を返す。 */
internal sealed interface Nip96Discovery {
    data class Api(val apiUrl: String) : Nip96Discovery
    data class Delegated(val url: String) : Nip96Discovery
}

internal fun parseNip96Discovery(body: String): Nip96Discovery? = runCatching {
    val obj = uploadJson.parseToJsonElement(body).jsonObject
    fun text(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotBlank() }
    text("api_url")?.takeIf { it.startsWith("https://") }?.let { return Nip96Discovery.Api(it) }
    text("delegated_to_url")?.let(::normalizeUploadServerUrl)?.let { Nip96Discovery.Delegated(it) }
}.getOrNull()

/** 本番の通信。Ktor の共通クライアントを使う。 */
@OptIn(ExperimentalEncodingApi::class)
object HttpMediaUploadTransport : MediaUploadTransport {
    private val apiUrls = mutableMapOf<String, String>()
    private val apiUrlsMutex = Mutex()

    override suspend fun upload(
        server: UploadServer,
        bytes: ByteArray,
        mimeType: String,
        signer: AccountSigner,
    ): MediaMetadata = when (server.type) {
        UploadServerType.Nip96 -> uploadNip96(nip96ApiUrl(server), bytes, mimeType, signer)
        UploadServerType.Blossom -> uploadBlossom(server, bytes, mimeType, signer)
    }

    private suspend fun nip96ApiUrl(server: UploadServer): String {
        if (server == NOSTR_BUILD_UPLOAD_SERVER) return NOSTR_BUILD_UPLOAD_URL
        apiUrlsMutex.withLock { apiUrls[server.url] }?.let { return it }
        val apiUrl = discoverNip96(server.url, allowDelegation = true)
            ?: error("${server.host} のアップロード先を確認できませんでした")
        apiUrlsMutex.withLock { apiUrls[server.url] = apiUrl }
        return apiUrl
    }

    private suspend fun discoverNip96(origin: String, allowDelegation: Boolean): String? {
        val response = withTimeout(10_000) { NostrRepository.httpClient.get("$origin/.well-known/nostr/nip96.json") }
        if (response.status.value !in 200..299) return null
        return when (val found = parseNip96Discovery(response.bodyAsText())) {
            is Nip96Discovery.Api -> found.apiUrl
            is Nip96Discovery.Delegated -> if (allowDelegation) discoverNip96(found.url, allowDelegation = false) else null
            null -> null
        }
    }

    private suspend fun uploadNip96(apiUrl: String, bytes: ByteArray, mimeType: String, signer: AccountSigner): MediaMetadata {
        // NIP-98: kind:27235 イベントを署名して Authorization ヘッダーに付与
        val authEvent = signer.sign(
            content = "",
            kind = 27235,
            tags = listOf(
                listOf("u", apiUrl),
                listOf("method", "POST"),
            ),
        )
        val authToken = Base64.encode(Json.encodeToString(authEvent).encodeToByteArray())
        val ext = mimeType.substringAfter('/').substringBefore(';').ifBlank { "jpg" }
        networkTraceLog { "[ImageUploader] NIP-96 url=$apiUrl bytes=${bytes.size} mimeType=$mimeType" }
        val response = withTimeout(120_000) {
            NostrRepository.httpClient.post(apiUrl) {
                header(HttpHeaders.Authorization, "Nostr $authToken")
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            // Ktor は key から "form-data; name=\"file\"" を自動生成し、
                            // headers の Content-Disposition 値と joinToString("; ") で結合する。
                            // そのため filename= のみ追加すれば OK。
                            append(
                                key = "file",
                                value = bytes,
                                headers = Headers.build {
                                    append(HttpHeaders.ContentType, mimeType)
                                    append(HttpHeaders.ContentDisposition, "filename=\"upload.$ext\"")
                                },
                            )
                        },
                    ),
                )
            }
        }
        val body = response.bodyAsText()
        networkTraceLog { "[ImageUploader] status=${response.status} body=$body" }
        if (response.status.value !in 200..299) {
            error("サーバーエラー ${response.status.value}: ${body.take(200)}")
        }
        val media = ImageUploader.parseMediaMetadata(body, mimeType) ?: error("URLが見つかりませんでした: ${body.take(200)}")
        return media.correctedForConvertedFile()
    }

    private suspend fun uploadBlossom(
        server: UploadServer,
        bytes: ByteArray,
        mimeType: String,
        signer: AccountSigner,
    ): MediaMetadata {
        val hash = sha256(bytes).toHex()
        val now = Clock.System.now().epochSeconds
        val auth = signer.sign(
            content = "Upload",
            kind = BLOSSOM_AUTH_KIND,
            tags = blossomUploadTags(server.host, hash, now, BLOSSOM_AUTH_TTL_SECONDS),
            createdAt = now,
        )
        networkTraceLog { "[ImageUploader] Blossom url=${server.url} bytes=${bytes.size} mimeType=$mimeType" }
        val response = withTimeout(120_000) {
            NostrRepository.httpClient.put("${server.url}/upload") {
                header(HttpHeaders.Authorization, nostrAuthorizationHeader(auth))
                header("X-SHA-256", hash)
                contentType(ContentType.parse(mimeType))
                setBody(bytes)
            }
        }
        val body = response.bodyAsText()
        networkTraceLog { "[ImageUploader] status=${response.status} body=${body.take(500)}" }
        identicalMediaOnServer(server, response.status.value, response.headers["X-Identical-Media"], mimeType)
            ?.let { return it }
        if (response.status.value !in 200..299) error(blossomFailure(response, body))
        val blob = parseBlossomBlobDescriptor(body, hash) ?: error("アップロードの応答を読めませんでした")
        return blob.toMediaMetadata(mimeType)
    }

    override suspend fun mirror(server: UploadServer, source: MediaMetadata, signer: AccountSigner): String {
        val hash = source.sha256 ?: error("ハッシュがないためコピーできません")
        val now = Clock.System.now().epochSeconds
        val auth = signer.sign(
            content = "Mirror",
            kind = BLOSSOM_AUTH_KIND,
            tags = blossomUploadTags(server.host, hash, now, BLOSSOM_AUTH_TTL_SECONDS),
            createdAt = now,
        )
        val response = withTimeout(120_000) {
            NostrRepository.httpClient.put("${server.url}/mirror") {
                header(HttpHeaders.Authorization, nostrAuthorizationHeader(auth))
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("url", source.url) }.toString())
            }
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) error(blossomFailure(response, body))
        return parseBlossomBlobDescriptor(body, hash)?.url ?: error("コピーの応答を読めませんでした")
    }

    private fun blossomFailure(response: HttpResponse, body: String): String {
        val reason = response.headers["X-Reason"]?.takeIf { it.isNotBlank() }
            ?: body.takeIf { it.isNotBlank() && !it.trimStart().startsWith("<") }?.take(200)
        return "サーバーエラー ${response.status.value}" + (reason?.let { ": $it" } ?: "")
    }

    override suspend fun detect(url: String): UploadServerDetection {
        val origin = normalizeUploadServerUrl(url) ?: return UploadServerDetection.NotUploadServer
        var unreachable = false
        // Web では、ブラウザが弾いた通信が Exception ではない例外（JsException）で届くので、Throwable で受ける。
        fun failed(e: Throwable) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            unreachable = true
        }
        val blossom = try {
            // 独自ヘッダーを付けると、ブラウザでは事前確認（OPTIONS）が要り、HEAD を許可していないサーバー
            // （blossom.primal.net など）で弾かれる。付けずに送っても、Blossom は認証がないので 401 を返す。
            val response = withTimeout(10_000) { NostrRepository.httpClient.head("$origin/upload") }
            looksLikeBlossomUploadProbe(
                status = response.status.value,
                contentType = response.headers[HttpHeaders.ContentType],
                hasReasonHeader = response.headers["X-Reason"] != null,
            )
        } catch (e: Throwable) {
            failed(e)
            false
        }
        if (blossom) return UploadServerDetection.Found(UploadServerType.Blossom)
        val nip96 = try {
            discoverNip96(origin, allowDelegation = true)
        } catch (e: Throwable) {
            failed(e)
            null
        }
        if (nip96 != null) {
            apiUrlsMutex.withLock { apiUrls[origin] = nip96 }
            return UploadServerDetection.Found(UploadServerType.Nip96)
        }
        return if (unreachable) UploadServerDetection.Unreachable else UploadServerDetection.NotUploadServer
    }

    /** Blossom の認証の有効期間。送る時間の長い動画でも切れないよう長めにする。 */
    private const val BLOSSOM_AUTH_TTL_SECONDS = 300L
}
