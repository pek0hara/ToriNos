package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 自分が送った[event]と、受け取ったリレー[relays]。 */
data class PublishedEvent(val event: NostrEvent, val relays: Set<String>)

/**
 * このアプリから送ったイベントを、取得し直さずに画面へ足すための通知。
 * 同じイベントが、受け取ったリレーが増えるたびに何度か流れることがある（受け取る側で ID で重ねる）。
 */
object OwnPublishedEvents {
    private val flow = MutableSharedFlow<PublishedEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<PublishedEvent> = flow.asSharedFlow()

    fun publish(event: NostrEvent, relays: Set<String>) {
        if (relays.isNotEmpty()) flow.tryEmit(PublishedEvent(event, relays))
    }
}
