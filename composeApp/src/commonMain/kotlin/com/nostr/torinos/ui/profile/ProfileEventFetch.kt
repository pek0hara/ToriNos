package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayRetryPolicy
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import kotlin.random.Random
import kotlinx.coroutines.delay

/**
 * プロフィール画面に出す最新の1件（リレーリスト・ステータス・フォロー一覧）を取り、終わったら閉じる。
 * 購読したままにすると、画面を重ねるだけで同時購読数の少ないリレー（8本など）の枠が埋まり、
 * ほかの取得が空きを待ったまま時間切れになる（実機、2026-12-27）。
 * どのリレーも答えなければ、間を空けて取り直す。[onEvent] は届くたびに呼び、同じイベントが重なることもある。
 */
internal suspend fun fetchLatestProfileEvent(
    idPrefix: String,
    filter: NostrFilter,
    relayUrl: String? = null,
    open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    retry: RelayRetryPolicy = RelayRetryPolicy.history(maxFailures = 3),
    onEvent: (NostrEvent) -> Unit,
) {
    var failures = 0
    while (true) {
        val result = fetchFiniteEvents(
            SubscriptionSpec(
                id = "$idPrefix-${Random.nextLong().toULong().toString(36)}",
                filters = listOf(filter),
                target = relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled,
                behavior = SubscriptionBehavior.Fetch(TIMEOUT_MS),
            ),
            open = open,
            onEvent = { _, event -> onEvent(event) },
        )
        if (result.anyAnswered) return
        delay(retry.delayAfter(++failures) ?: return)
    }
}

private const val TIMEOUT_MS = 10_000L
