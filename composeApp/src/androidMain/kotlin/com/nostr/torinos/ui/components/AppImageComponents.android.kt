package com.nostr.torinos.ui.components

import android.os.Build
import coil3.ComponentRegistry
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder

// Android の Coil は OS のデコーダーを使うので、HEIC (Android 9 以降) や AVIF (Android 12 以降) もそのまま読める。
// GIF・アニメーション WebP は coil-gif で動かす。Android 9 以降は OS の AnimatedImageDrawable、それより前は GIF だけを Movie で読む。
internal actual fun ComponentRegistry.Builder.addPlatformImageDecoders() {
    val animated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedImageDecoder.Factory() else GifDecoder.Factory()
    add(AnimatedOnlyDecoderFactory(animated))
}
