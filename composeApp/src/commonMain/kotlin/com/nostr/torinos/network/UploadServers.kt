package com.nostr.torinos.network

import kotlinx.serialization.Serializable

/** アップロード先の方式。Blossom（BUD-01/02）か NIP-96。 */
@Serializable
enum class UploadServerType { Blossom, Nip96 }

/** アップロード先。[url] は `https://ホスト` の形（パスと末尾の `/` は持たない）。 */
@Serializable
data class UploadServer(val url: String, val type: UploadServerType) {
    val host: String get() = url.substringAfter("://")
}

/** Blossom のサーバー一覧（BUD-03）。 */
const val BLOSSOM_SERVER_LIST_KIND = 10063

/** NIP-96 のサーバー一覧。 */
const val NIP96_SERVER_LIST_KIND = 10096

val NOSTR_BUILD_UPLOAD_SERVER = UploadServer("https://nostr.build", UploadServerType.Nip96)
val YABUME_UPLOAD_SERVER = UploadServer("https://yabu.me", UploadServerType.Nip96)
val BLOSSOM_BAND_UPLOAD_SERVER = UploadServer("https://blossom.band", UploadServerType.Blossom)

/** 一覧に入っていなくても選べる、最初から用意したアップロード先。先頭が既定。 */
val BUILTIN_UPLOAD_SERVERS = listOf(NOSTR_BUILD_UPLOAD_SERVER, YABUME_UPLOAD_SERVER, BLOSSOM_BAND_UPLOAD_SERVER)

/** 端末にアカウントごとに保存する、メイン・予備・ミラーの設定。 */
@Serializable
data class UploadPreferences(
    val main: UploadServer? = null,
    val backup: UploadServer? = null,
    val mirror: Boolean = false,
)

private val hostPattern = Regex("^[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:[0-9]{1,5})?$")

/**
 * 入力やタグのアップロード先の URL を `https://ホスト` に揃える。スキームがなければ `https://` を補い、
 * パス・クエリ・末尾の `/` は外す。`https` 以外のスキームや、ホストとして読めないものは null。
 */
fun normalizeUploadServerUrl(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    val rest = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring("https://".length)
        trimmed.contains("://") -> return null
        else -> trimmed
    }
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
    if (!hostPattern.matches(authority)) return null
    if (!authority.substringBefore(':').contains('.') && authority.substringBefore(':') != "localhost") return null
    return "https://$authority"
}

/** 一覧のイベントの `server` タグを、順番どおりに読む。読めないものと重複は外す。 */
fun uploadServerUrlsFromTags(tags: List<List<String>>): List<String> =
    tags.asSequence()
        .filter { it.firstOrNull() == "server" }
        .mapNotNull { it.getOrNull(1)?.let(::normalizeUploadServerUrl) }
        .distinct()
        .toList()

/**
 * 一覧のイベントのタグを作り直す。`server` 以外のタグはそのまま残す。
 * [add] は末尾に足し、[remove] は外し、[first] は先頭へ動かす（なければ先頭に足す）。
 */
fun updatedUploadServerTags(
    tags: List<List<String>>,
    add: String? = null,
    remove: String? = null,
    first: String? = null,
): List<List<String>> {
    val servers = uploadServerUrlsFromTags(tags).toMutableList()
    add?.let { if (it !in servers) servers += it }
    remove?.let { servers.remove(it) }
    first?.let {
        servers.remove(it)
        servers.add(0, it)
    }
    val others = tags.filter { it.firstOrNull() != "server" }
    return servers.map { listOf("server", it) } + others
}

/** 選べるアップロード先。最初から用意したもの、NIP-96 の一覧、Blossom の一覧の順。 */
fun availableUploadServers(blossom: List<String>, nip96: List<String>): List<UploadServer> =
    (
        BUILTIN_UPLOAD_SERVERS +
            nip96.map { UploadServer(it, UploadServerType.Nip96) } +
            blossom.map { UploadServer(it, UploadServerType.Blossom) }
        ).distinct()

/**
 * 送る順番。メイン（選べないものなら nostr.build）、予備があればその次。
 * 予備はメインで失敗したときだけ使い、それ以外には回さない。
 */
fun uploadPlan(available: List<UploadServer>, prefs: UploadPreferences): List<UploadServer> {
    val main = prefs.main?.takeIf { it in available } ?: NOSTR_BUILD_UPLOAD_SERVER
    val backup = prefs.backup?.takeIf { it in available && it != main }
    return listOfNotNull(main, backup)
}

/**
 * [uploadedTo] に上げたファイルをコピーする先。自分の Blossom の一覧（kind:10063）にあるサーバーだけで、
 * 最初から用意した候補（blossom.band）でも一覧になければコピーしない。
 * ミラーはオンで、確認なしで署名でき、Blossom に上げたときだけ。
 */
fun mirrorTargets(
    listedBlossom: List<String>,
    uploadedTo: UploadServer,
    prefs: UploadPreferences,
    signsSilently: Boolean,
): List<UploadServer> {
    if (!prefs.mirror || !signsSilently || uploadedTo.type != UploadServerType.Blossom) return emptyList()
    return listedBlossom.map { UploadServer(it, UploadServerType.Blossom) }.filter { it != uploadedTo }
}

/** ミラーを使えるか。メインと一覧を合わせて、Blossom のサーバーが2つ以上あるとき。 */
fun mirrorAvailable(listedBlossom: List<String>, main: UploadServer): Boolean =
    (listedBlossom + listOfNotNull(main.url.takeIf { main.type == UploadServerType.Blossom })).distinct().size >= 2

/**
 * `HEAD /upload`（BUD-06）の応答から、Blossom のサーバーかを見る。
 * Blossom は認証なしの問い合わせに 401 や 400 を返し、`X-Reason` を付けることが多い。
 * HTML の画面を返すもの（nostr.build の 200 など）や 404・405 は Blossom ではない。
 */
fun looksLikeBlossomUploadProbe(status: Int, contentType: String?, hasReasonHeader: Boolean): Boolean {
    if (hasReasonHeader) return true
    val html = contentType?.lowercase()?.contains("text/html") == true
    return when (status) {
        400, 401, 402, 403, 411, 413, 415 -> !html
        in 200..299 -> !html
        else -> false
    }
}
