package com.nostr.torinos.ui.connection

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel

/**
 * 開いているつながりマップ1つ分。画面を離れても（長押しでプロフィールへ移っても）図・配置・拡大と位置を残す
 * （docs/connection-map-design.md C14）。
 */
internal class ConnectionMapSession(
    val root: String,
    val scope: CoroutineScope,
    val controller: ConnectionMapController,
    val layout: ConnectionLayout = ConnectionLayout(),
) {
    var zoom: Float = 1f
    var pan: Offset = Offset.Zero
}

/** マップは1つだけ残す。別の人を中心に開いたら、前のものは捨てる。 */
internal object ConnectionMapSessions {
    private var current: ConnectionMapSession? = null

    fun obtain(root: String, create: () -> ConnectionMapSession): ConnectionMapSession {
        current?.takeIf { it.root == root }?.let { return it }
        current?.scope?.cancel()
        return create().also { current = it }
    }

    /** マップの戻るで閉じたとき。次に開くと最初からになる。 */
    fun close(root: String) {
        val session = current?.takeIf { it.root == root } ?: return
        session.scope.cancel()
        current = null
    }

    fun clear() {
        current?.scope?.cancel()
        current = null
    }
}
