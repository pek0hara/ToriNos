package com.nostr.torinos.push

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.crypto.sha256
import com.nostr.torinos.crypto.toHex
import com.nostr.torinos.network.NostrRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64

/** 通知サーバーの場所（docs/push-notification-app-design.md 5.2）。NIP-98 の `u` もここから作る。 */
object PushServerConfig {
    // TODO(push): デプロイ後に `https://torinos-push.<サブドメイン>.workers.dev` を入れる。空のあいだは通知を使えない。
    const val baseUrl: String = ""
}

sealed interface PushApiResult {
    data object Ok : PushApiResult
    /** 同じ秒に同じ要求を署名すると、NIP-98 のイベント ID が同じになって弾かれる。 */
    data object Replay : PushApiResult
    data object TooManyDevices : PushApiResult
    /** 端末がない、または証拠（署名・トークン）が合わない。 */
    data object NotFound : PushApiResult
    data class Failed(val reason: String) : PushApiResult
}

data class PushRegistration(
    val deviceId: String,
    val platform: String,
    val pushToken: String,
    val locale: String,
    val prefs: PushPrefs,
)

/**
 * `server/push` の API。新しい登録だけ NIP-98 で署名し、ほかは登録済みの FCM トークンで認証する
 * （docs/push-notification-app-design.md 3章）。
 */
interface PushApi {
    suspend fun register(signer: AccountSigner, registration: PushRegistration): PushApiResult
    suspend fun unregister(deviceId: String, pushToken: String): PushApiResult
    suspend fun updatePrefs(deviceId: String, pushToken: String, prefs: PushPrefs): PushApiResult
    suspend fun updateToken(deviceId: String, oldToken: String, newToken: String): PushApiResult
}

internal fun nip98Tags(url: String, method: String, body: String?): List<List<String>> = buildList {
    add(listOf("u", url))
    add(listOf("method", method))
    if (!body.isNullOrEmpty()) add(listOf("payload", sha256(body.encodeToByteArray()).toHex()))
}

private val apiJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

@Serializable
private data class RegistrationBody(
    val deviceId: String,
    val platform: String,
    val pushToken: String,
    val locale: String,
    val notifications: PushPrefs,
)

@Serializable
private data class TokenBody(val pushToken: String)

internal fun registrationBody(r: PushRegistration): String =
    apiJson.encodeToString(RegistrationBody.serializer(), RegistrationBody(r.deviceId, r.platform, r.pushToken, r.locale, r.prefs))

internal fun pushApiResult(status: Int, body: String): PushApiResult {
    if (status in 200..299) return PushApiResult.Ok
    val error = runCatching { apiJson.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
    return when {
        status == 401 && error == "replay" -> PushApiResult.Replay
        status == 409 && error == "too_many_devices" -> PushApiResult.TooManyDevices
        status == 404 -> PushApiResult.NotFound
        else -> PushApiResult.Failed("$status ${error ?: ""}".trim())
    }
}

internal class KtorPushApi(
    private val baseUrl: String,
    private val client: () -> HttpClient = { NostrRepository.httpClient },
) : PushApi {
    override suspend fun register(signer: AccountSigner, registration: PushRegistration): PushApiResult {
        val url = "$baseUrl/v1/devices"
        val body = registrationBody(registration)
        val event = signer.sign(content = "", kind = 27235, tags = nip98Tags(url, "POST", body))
        val auth = "Nostr " + Base64.encode(Json.encodeToString(event).encodeToByteArray())
        return send(HttpMethod.Post, url, body) { header(HttpHeaders.Authorization, auth) }
    }

    override suspend fun unregister(deviceId: String, pushToken: String): PushApiResult =
        send(HttpMethod.Delete, "$baseUrl/v1/devices/$deviceId", null) { header(PushTokenHeader, pushToken) }

    override suspend fun updatePrefs(deviceId: String, pushToken: String, prefs: PushPrefs): PushApiResult =
        send(HttpMethod.Patch, "$baseUrl/v1/devices/$deviceId/notifications", apiJson.encodeToString(PushPrefs.serializer(), prefs)) {
            header(PushTokenHeader, pushToken)
        }

    override suspend fun updateToken(deviceId: String, oldToken: String, newToken: String): PushApiResult =
        send(HttpMethod.Patch, "$baseUrl/v1/devices/$deviceId/token", apiJson.encodeToString(TokenBody.serializer(), TokenBody(newToken))) {
            header(PushTokenHeader, oldToken)
        }

    private suspend fun send(
        method: HttpMethod,
        url: String,
        body: String?,
        configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit,
    ): PushApiResult = try {
        val response = withTimeout(15_000) {
            client().request(url) {
                this.method = method
                configure()
                if (body != null) setBody(TextContent(body, ContentType.Application.Json))
            }
        }
        pushApiResult(response.status.value, response.bodyAsText())
    } catch (e: TimeoutCancellationException) {
        // 時間切れは呼び出し元のキャンセルではないので、失敗として返す。
        PushApiResult.Failed("timeout")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // URL・トークンはログに出さない。
        PushApiResult.Failed(e::class.simpleName ?: "error")
    }

    private companion object {
        const val PushTokenHeader = "X-Push-Token"
    }
}
