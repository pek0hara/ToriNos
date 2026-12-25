package com.nostr.torinos.ui.connection

import com.nostr.torinos.ui.components.HapticCue
import com.nostr.torinos.ui.components.toggleCue

/**
 * 人をタップしたときの触覚（docs/haptic-feedback-design.md、docs/connection-map-design.md C20）。
 * 広げるときだけ「切り替えてオン」。広げた人を選ぶだけ・取得中・図にいない人では鳴らさない（H4）。
 */
internal fun connectionTapCue(pubkey: String, graph: ConnectionGraph, loading: Set<String>): HapticCue? = when {
    pubkey !in graph.nodes || pubkey in loading || pubkey in graph.expanded -> null
    else -> HapticCue.ToggleOn
}

/** カードの「閉じる／広げる」の触覚。取得中で何も起きないときは鳴らさない（H4）。 */
internal fun connectionToggleCue(pubkey: String, graph: ConnectionGraph, loading: Set<String>): HapticCue? = when {
    pubkey !in graph.nodes || pubkey in loading -> null
    else -> toggleCue(turningOn = pubkey !in graph.expanded)
}
