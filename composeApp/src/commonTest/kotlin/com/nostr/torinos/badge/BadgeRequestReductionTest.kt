package com.nostr.torinos.badge

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** プロフィールを開くたびにバッジのリクエストが多すぎた件（2026-12-01 の計測で1セッション147回）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class BadgeRequestReductionTest {
    private val relays = setOf("wss://one.example")
    private val other = "f".repeat(64)
    private val data get() = listOf(badgeEvent(10008, tags = badgePair().tags), badgeAward(), badgeDefinition())

    private fun List<SubscriptionSpec>.countKind(kind: Int) = count { spec -> spec.filters.any { it.kinds == listOf(kind) } }

    @Test fun authorsAppearingOneAfterAnotherAreFetchedTogether() = runTest {
        // フィードのカードは少しずつ出てくる。待つ間に出てきた人は1回の問い合わせにまとめる。
        val requests = mutableListOf<SubscriptionSpec>()
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { requests += it; badgeResponse(it, emptyList()) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays })
        val first = repo.acquire(badgeOwner)
        advanceTimeBy(300); runCurrent()
        val second = repo.acquire(other)
        advanceTimeBy(BADGE_BATCH_DELAY_MS + 1); runCurrent()

        val selections = requests.filter { spec -> spec.filters.any { it.kinds == listOf(10008) } }
        assertEquals(1, selections.size)
        assertEquals(listOf(badgeOwner, other).sorted(), selections.single().filters.first { it.kinds == listOf(10008) }.authors)
        first(); second(); repo.close()
    }

    @Test fun displayingBadgesDoesNotCheckDeletions() = runTest {
        // フィードやプロフィールで並べるだけのときは削除を確かめない（問い合わせの4割を占めていた）。
        val requests = mutableListOf<SubscriptionSpec>()
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { requests += it; badgeResponse(it, data) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays })
        val release = repo.acquire(badgeOwner)
        advanceTimeBy(BADGE_BATCH_DELAY_MS + 1); runCurrent()

        assertEquals(1, repo.observe(badgeOwner).value.badges.size)
        assertEquals(0, requests.countKind(5))
        release(); repo.close()
    }

    @Test fun openingTheBadgeListChecksDeletionsAndRemovesDeletedBadges() = runTest {
        val deletion = badgeEvent(5, badgeIssuer, tags = listOf(listOf("e", badgeAward().id)), id = "1".repeat(64))
        val requests = mutableListOf<SubscriptionSpec>()
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { requests += it; badgeResponse(it, data + deletion) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays })
        repo.refresh(setOf(badgeOwner))
        assertEquals(1, repo.observe(badgeOwner).value.badges.size)

        repo.checkDeletions(badgeOwner)
        runCurrent()
        assertTrue(requests.countKind(5) > 0)
        assertEquals(0, repo.observe(badgeOwner).value.badges.size)
        repo.close()
    }

    @Test fun deletionCheckIsReusedWhileTheBadgeListIsFresh() = runTest {
        // 削除の確認は表示リストと同じくらいの期間使い回す（以前は30秒で毎回問い合わせていた）。
        var now = 0L
        val requests = mutableListOf<SubscriptionSpec>()
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { requests += it; badgeResponse(it, data) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays }, nowMillis = { now })
        // 1回目は授与のリレーヒントがまだ分からず、2回目で送り先が増える。送り先がそろった後で比べる。
        repo.refresh(setOf(badgeOwner), forceDependencies = true)
        repo.refresh(setOf(badgeOwner))
        repo.checkDeletions(badgeOwner); runCurrent()
        val deletions = requests.countKind(5)
        assertTrue(deletions > 0)

        now = 120_000
        repo.checkDeletions(badgeOwner); runCurrent()
        assertEquals(deletions, requests.countKind(5))

        now = BADGE_DELETION_CHECK_TTL_MS + 1
        repo.checkDeletions(badgeOwner); runCurrent()
        assertTrue(requests.countKind(5) > deletions)
        repo.close()
    }

    @Test fun emptyDeletionCheckIsAlsoReused() = runTest {
        var time = 0L
        var opened = 0
        val queries = BadgeFetchCoordinator(BadgeTransport(open = { opened++; badgeResponse(it, emptyList()) }, validate = { true },
            validationDispatcher = StandardTestDispatcher(testScheduler)), now = { time })
        val filter = listOf(NostrFilter(kinds = listOf(5), authors = listOf(badgeOwner), eTags = listOf("c".repeat(64))))
        queries.fetch(filter, relays, BADGE_DELETION_CHECK_TTL_MS, emptyTtlMillis = BADGE_DELETION_CHECK_EMPTY_TTL_MS)
        time = 120_000
        queries.fetch(filter, relays, BADGE_DELETION_CHECK_TTL_MS, emptyTtlMillis = BADGE_DELETION_CHECK_EMPTY_TTL_MS)
        assertEquals(1, opened)
        time = BADGE_DELETION_CHECK_EMPTY_TTL_MS + 1
        queries.fetch(filter, relays, BADGE_DELETION_CHECK_TTL_MS, emptyTtlMillis = BADGE_DELETION_CHECK_EMPTY_TTL_MS)
        assertEquals(2, opened)
    }

    @Test fun knownRelayListIsUsedInsteadOfAskingAgain() = runTest {
        // プロフィール画面などが取ったリレーリスト（RelayListEventCache）があれば、バッジ用に取り直さない。
        val requests = mutableListOf<SubscriptionSpec>()
        val relayList = badgeEvent(10002, tags = listOf(listOf("r", "wss://outbox.example", "write")), id = "9".repeat(64))
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { requests += it; badgeResponse(it, data) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays },
            knownRelayList = { pubkey -> relayList.takeIf { pubkey == badgeOwner } })
        repo.refresh(setOf(badgeOwner))

        // 本人の分は聞かない（バッジの発行者の分は別に聞く）。
        assertEquals(0, requests.count { spec -> spec.filters.any { it.kinds == listOf(10002) && badgeOwner in it.authors.orEmpty() } })
        // 知っているリレーリストの write リレーにも問い合わせる。
        assertTrue("wss://outbox.example" in repo.relaysFor(setOf(badgeOwner)))
        repo.close()
    }

    @Test fun relayListFetchedForBadgesIsShared() = runTest {
        val relayList = badgeEvent(10002, tags = listOf(listOf("r", "wss://outbox.example")), id = "9".repeat(64))
        val shared = mutableListOf<NostrEvent>()
        val repo = BadgeRepository(backgroundScope, BadgeTransport(open = { badgeResponse(it, data + relayList) },
            validate = { true }, validationDispatcher = StandardTestDispatcher(testScheduler)), { relays },
            knownRelayList = { null }, shareRelayList = { shared += it })
        repo.refresh(setOf(badgeOwner))

        assertEquals(listOf(relayList.id), shared.map { it.id }.distinct())
        repo.close()
    }
}
