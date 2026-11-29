package com.nostr.torinos.ui.components

import coil3.ComponentRegistry

// Web 版の Coil は Skia で読むので AVIF・HEIC は読めない。ブラウザのデコーダーを使う部品はまだない。
internal actual fun ComponentRegistry.Builder.addPlatformImageDecoders() = Unit
