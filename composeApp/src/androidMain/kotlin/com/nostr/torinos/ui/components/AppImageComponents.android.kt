package com.nostr.torinos.ui.components

import coil3.ComponentRegistry

// Android の Coil は OS のデコーダーを使うので、HEIC (Android 9 以降) や AVIF (Android 12 以降) もそのまま読める。
internal actual fun ComponentRegistry.Builder.addPlatformImageDecoders() = Unit
