package com.nostr.torinos.ui.components

import coil3.ComponentRegistry

// Web 版の Coil は Skia で読むので AVIF・HEIC は読めない。ブラウザのデコーダーを使う部品はまだない。
// GIF・アニメーション WebP は iOS と同じく Skia の Codec で全コマ読んで動かす。
internal actual fun ComponentRegistry.Builder.addPlatformImageDecoders() {
    addAnimatedSkiaDecoder()
}
