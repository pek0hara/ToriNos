package com.nostr.torinos.network

import com.nostr.torinos.model.NostrFilter
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 同じ購読IDで ID 指定の問い合わせを送り直したとき、前に届いたイベントも、求め直したものはもう一度届ける。
 * フィードの引用先の購読で、一度届いた引用先を画面の状態から外したあと求め直すと、重複として捨てられて
 * 引用カードが出なかった（反応タブ、2026-12-12）。
 */
class SubscriptionRedeliveryTest {
    @Test
    fun requestedIdsAreDeliveredAgainAfterResubscribe() {
        val record = ActiveSubscriptionRecord(
            filters = listOf(NostrFilter(ids = listOf("a"))),
            target = RelayTarget.AllEnabled,
            behavior = SubscriptionBehavior.Live,
        )
        assertTrue(record.seenEventIds.add("a"))
        assertTrue(record.seenEventIds.add("b"))

        record.allowRedeliveryOfRequestedIds(listOf(NostrFilter(ids = listOf("a"))))

        assertTrue(record.seenEventIds.add("a"))
        assertFalse(record.seenEventIds.add("b"))
    }
}
