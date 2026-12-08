package com.nostr.torinos.ui.components

import androidx.compose.runtime.mutableStateMapOf

/**
 * カスタム絵文字の幅を高さの何倍にするか。横長の絵文字は潰さず、極端に長いものと縦長は抑える。
 * 縦長を広げないのは、文字の行やマスの高さを変えないため。
 */
internal fun customEmojiWidthRatio(width: Float, height: Float): Float {
    if (!(width > 0f) || !(height > 0f)) return 1f
    val ratio = width / height
    return if (ratio.isFinite()) ratio.coerceIn(1f, MAX_CUSTOM_EMOJI_WIDTH_RATIO) else 1f
}

internal const val MAX_CUSTOM_EMOJI_WIDTH_RATIO = 3f

/**
 * 読み込んだカスタム絵文字の縦横比（URL → 幅/高さ）。画像を読むまで幅は分からないので、
 * 最初は正方形で出し、読めたらここに覚えて横長に広げる。スクロールで作り直しても跳ねないよう、画面をまたいで共有する。
 */
internal object EmojiAspectRatios {
    private val ratios = mutableStateMapOf<String, Float>()

    /** 分からなければ 1（正方形）。Compose の中で読むと、分かったときに描き直される。 */
    fun of(url: String): Float = ratios[url] ?: 1f

    fun record(url: String, width: Float, height: Float) {
        val ratio = customEmojiWidthRatio(width, height)
        if (ratios[url] != ratio) ratios[url] = ratio
    }
}
