package com.nostr.torinos.ui.components

import coil3.ComponentRegistry
import coil3.map.Mapper
import coil3.request.Options

/**
 * 画像の URL を、読み込める形に直す。
 *
 * - 前後の空白・改行を除く。プロフィールのアイコンに `" https://…"` と書く人がいて、Coil は前に空白があると
 *   読み込み方を決められない(`Unable to create a fetcher`)。後ろの空白は `%20` になり、サーバーによっては見つからない
 * - 平文の `http://` は `https://` にする。iOS (ATS) も Android (targetSdk 28 以降) も平文の通信を既定で通さず、
 *   Web 版も https のページからは読めないので、http のままではどの版でも出ない
 */
internal fun normalizeImageUrl(url: String): String {
    val trimmed = url.trim()
    return if (trimmed.startsWith("http://", ignoreCase = true)) {
        "https://" + trimmed.substring("http://".length)
    } else {
        trimmed
    }
}

/** 文字列で渡された画像の URL を [normalizeImageUrl] で直す。Coil の既定の String → Uri の変換より前に動く。 */
private object ImageUrlMapper : Mapper<String, String> {
    override fun map(data: String, options: Options): String? =
        normalizeImageUrl(data).takeIf { it != data }
}

/** アプリの画像読み込みに足す部品。各版の ImageLoader を作るところで呼ぶ。 */
internal fun ComponentRegistry.Builder.addAppImageComponents(): ComponentRegistry.Builder = apply {
    add(ImageUrlMapper)
    addPlatformImageDecoders()
}

/**
 * その版の標準のデコーダーでは読めない形式のためのデコーダー。iOS は AVIF・HEIC を ImageIO で読む。
 * GIF・アニメーション WebP を動かすデコーダーもここで足す（Android は coil-gif、iOS・Web は Skia の Codec）。
 */
internal expect fun ComponentRegistry.Builder.addPlatformImageDecoders()
