package com.nostr.torinos.ui.components

import coil3.Extras
import coil3.ImageLoader
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.getExtra
import coil3.request.Options

/**
 * 画像を動かすか。[buildNetworkImageRequest] の `animate = false`（タイムラインの画像など）で false になる。
 * docs/gif-support-design.md §3.1。
 */
internal val AnimateImagesKey = Extras.Key(default = true)

/**
 * アニメーション用のデコーダーを、動かすリクエストのときだけ使う。動かさないときは null を返して標準のデコーダーに任せ、
 * 先頭のコマだけを表示サイズで読ませる（全コマを読んでから先頭だけ使う無駄を避ける）。
 */
internal class AnimatedOnlyDecoderFactory(private val delegate: Decoder.Factory) : Decoder.Factory {
    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? =
        if (options.getExtra(AnimateImagesKey)) delegate.create(result, options, imageLoader) else null
}
