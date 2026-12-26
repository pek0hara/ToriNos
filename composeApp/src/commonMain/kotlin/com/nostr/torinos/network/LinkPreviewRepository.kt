package com.nostr.torinos.network

import com.nostr.torinos.createHttpClient
import com.nostr.torinos.util.TtlFetchCache
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.charset
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.charsets.Charset
import io.ktor.utils.io.charsets.Charsets
import io.ktor.utils.io.charsets.decode
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

data class LinkPreview(
    val url: String,
    val title: String,
    val description: String? = null,
    val imageUrl: String? = null,
    val siteName: String? = null,
)

object LinkPreviewRepository {
    private val httpClient = createHttpClient()
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cache = TtlFetchCache<String, LinkPreview>(
        scope = fetchScope,
        maximumSize = MaxCacheEntries,
        successTtlMillis = SuccessTtlMillis,
        failureTtlMillis = FailureTtlMillis,
        name = "LinkPreviewRepository",
    )

    suspend fun fetch(url: String): LinkPreview? {
        if (!isSafeLinkPreviewUrl(url)) return null
        return cache.get(url) { doFetch(url) }
    }

    private suspend fun doFetch(url: String): LinkPreview? = runCatching {
        withTimeout(5_000) {
            // execute の中で本文を流しながら読む（get だと本文を全部受け取ってから返るため、上限が効かない）。
            httpClient.prepareGet(url) {
                header(HttpHeaders.Accept, "text/html,application/xhtml+xml")
                header(HttpHeaders.UserAgent, "ToriNos/1.0 LinkPreview")
            }.execute { response ->
                if (!response.status.isSuccess()) return@execute null
                if (!isSafeLinkPreviewUrl(response.request.url.toString())) return@execute null
                if (!isHtmlContentType(response.contentType())) return@execute null
                val bytes = response.bodyAsChannel().readRemaining(MaxHtmlBytes).readByteArray()
                parsePreview(url, decodeHtml(bytes, response.charset()).take(MaxHtmlChars))
            }
        }
    }.getOrNull()

    private fun parsePreview(url: String, html: String): LinkPreview? {
        val title = metaContent(html, "property", "og:title")
            ?: metaContent(html, "name", "twitter:title")
            ?: htmlTitle(html)
            ?: return null
        val description = metaContent(html, "property", "og:description")
            ?: metaContent(html, "name", "description")
            ?: metaContent(html, "name", "twitter:description")
        val imageUrl = metaContent(html, "property", "og:image")
            ?: metaContent(html, "name", "twitter:image")
        val siteName = metaContent(html, "property", "og:site_name")
            ?: runCatching { Url(url).host }.getOrNull()

        return LinkPreview(
            url = url,
            title = title.cleanPreviewText(),
            description = description?.cleanPreviewText()?.takeIf { it.isNotBlank() },
            imageUrl = imageUrl?.resolveAgainst(url),
            siteName = siteName?.cleanPreviewText()?.takeIf { it.isNotBlank() },
        )
    }

    private fun metaContent(html: String, keyAttribute: String, keyValue: String): String? {
        val metaTag = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.value }
            .firstOrNull { tag ->
                tag.attributeValue(keyAttribute)?.equals(keyValue, ignoreCase = true) == true
            }
            ?: return null
        return metaTag.attributeValue("content")?.takeIf { it.isNotBlank() }
    }

    private fun htmlTitle(html: String): String? =
        Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }

    private fun String.attributeValue(name: String): String? =
        Regex("""\b$name\s*=\s*(["'])(.*?)\1""", RegexOption.IGNORE_CASE)
            .find(this)
            ?.groupValues
            ?.getOrNull(2)
            ?.htmlDecode()

    private fun String.cleanPreviewText(): String =
        htmlDecode()
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun String.htmlDecode(): String =
        replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private fun String.resolveAgainst(baseUrl: String): String? {
        val value = trim()
        if (value.startsWith("http://") || value.startsWith("https://")) {
            return value.takeIf(::isSafeLinkPreviewUrl)
        }
        val base = runCatching { Url(baseUrl) }.getOrNull() ?: return null
        return when {
            value.startsWith("//") -> "${base.protocol.name}:$value"
            value.startsWith("/") -> "${base.protocol.name}://${base.host}$value"
            else -> null
        }?.takeIf(::isSafeLinkPreviewUrl)
    }

    private const val MaxHtmlBytes = 512 * 1024L
    private const val MaxHtmlChars = 200_000
    private const val MaxCacheEntries = 200
    private const val SuccessTtlMillis = 60 * 60 * 1_000L
    private const val FailureTtlMillis = 2 * 60 * 1_000L
}

/** HTML 以外（動画・画像・PDF など）は本文を読まない。種類が書かれていなければ読んでみる。 */
internal fun isHtmlContentType(type: ContentType?): Boolean =
    type == null || type.match(ContentType.Text.Html) || type.match(ContentType("application", "xhtml+xml"))

/** 途中で切った本文を文字にする。末尾の切れた文字で全体が読めなくならないよう、UTF-8 以外は最後の改行までを使う。 */
internal fun decodeHtml(bytes: ByteArray, charset: Charset?): String {
    if (charset == null || charset == Charsets.UTF_8) return bytes.decodeToString()
    val end = bytes.lastIndexOf('\n'.code.toByte()).takeIf { it >= 0 } ?: bytes.size
    return charset.newDecoder().decode(Buffer().apply { write(bytes, 0, end) })
}

internal fun isSafeLinkPreviewUrl(value: String): Boolean {
    val url = runCatching { Url(value) }.getOrNull() ?: return false
    if (url.protocol.name != "https") return false

    val host = url.host.trim().lowercase().trimEnd('.')
    if (host.isBlank()) return false
    if (host == "localhost" || host.endsWith(".localhost")) return false
    if (host.contains(":")) return false
    if (host.isPrivateIpv4Literal()) return false
    if (host.endsWith(".local") || host.endsWith(".internal")) return false
    return true
}

private fun String.isPrivateIpv4Literal(): Boolean {
    val parts = split(".")
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    val first = octets[0]
    val second = octets[1]
    return first == 0 ||
        first == 10 ||
        first == 127 ||
        first == 169 && second == 254 ||
        first == 172 && second in 16..31 ||
        first == 192 && second == 168 ||
        first >= 224
}
