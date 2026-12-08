package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * フォロータブが受け取った返信（kind 1）を、反応タブへ回す（docs/reaction-feed-design.md 第3版 G10）。アカウントごとに1つ。
 * 返信かどうかはリレー側で絞れないので、反応タブは kind 1 の過去分を自分では取らず、ここから受ける。
 * 反応タブが後から開いても受けられるよう、新しいものから [capacity] 件までを持つ。
 * 同じ返信を2回渡さないのは渡す側（[FeedController]）が受け持つ。
 */
class FollowedReplyShare(capacity: Int = DEFAULT_CAPACITY) {
    private val flow = MutableSharedFlow<NostrEvent>(
        replay = capacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** これまでに渡された返信（古い順）と、そのあとに渡される返信。 */
    val replies: SharedFlow<NostrEvent> = flow.asSharedFlow()

    fun publish(reply: NostrEvent) {
        flow.tryEmit(reply)
    }

    companion object {
        const val DEFAULT_CAPACITY = 2_000
    }
}
