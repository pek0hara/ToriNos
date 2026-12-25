package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.outbox.assignAuthorsToRelays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeedOutboxTest {
    private val relays = listOf("wss://yabu", "wss://wired", "wss://kojira", "wss://nos")

    @Test
    fun eachAuthorGetsRedundancyRelaysFromTheirWriteRelays() {
        val write = mapOf(
            "a" to setOf("wss://yabu", "wss://wired", "wss://kojira"),
            "b" to setOf("wss://yabu", "wss://wired", "wss://nos"),
            "c" to setOf("wss://yabu", "wss://kojira"),
        )
        val assignment = assignAuthorsToRelays(write.keys, write, emptyMap(), relays, redundancy = 2)

        assertEquals(setOf("wss://yabu", "wss://wired"), assignment["a"])
        assertEquals(setOf("wss://yabu", "wss://wired"), assignment["b"])
        // wired に書いていない人は、残りの候補から2本目を選ぶ。
        assertEquals(setOf("wss://yabu", "wss://kojira"), assignment["c"])
    }

    @Test
    fun redundancyOneUsesTheRelayShareByTheMostAuthors() {
        val write = mapOf(
            "a" to setOf("wss://yabu", "wss://wired"),
            "b" to setOf("wss://yabu", "wss://nos"),
            "c" to setOf("wss://wired", "wss://kojira"),
        )
        val assignment = assignAuthorsToRelays(write.keys, write, emptyMap(), relays, redundancy = 1)

        assertEquals(setOf("wss://yabu"), assignment["a"])
        assertEquals(setOf("wss://yabu"), assignment["b"])
        // 同点（wired と kojira）は一覧の順で先のリレー。
        assertEquals(setOf("wss://wired"), assignment["c"])
    }

    @Test
    fun authorWritingToOneUsableRelayGetsOnlyThatRelay() {
        val write = mapOf("a" to setOf("wss://nos", "wss://elsewhere"))
        val assignment = assignAuthorsToRelays(write.keys, write, emptyMap(), relays, redundancy = 2)

        assertEquals(setOf("wss://nos"), assignment["a"])
    }

    @Test
    fun unknownOrUnreachableAuthorsAreFetchedFromEveryRelay() {
        val write = mapOf(
            // kind:10002 を持っていない（取得済みで空）。
            "empty" to emptySet(),
            // 使用中のどのリレーにも書いていないと宣言している。
            "elsewhere" to setOf("wss://elsewhere"),
        )
        val assignment = assignAuthorsToRelays(listOf("empty", "elsewhere", "unknown"), write, emptyMap(), relays, redundancy = 2)

        assertEquals(relays.toSet(), assignment["empty"])
        assertEquals(relays.toSet(), assignment["elsewhere"])
        assertEquals(relays.toSet(), assignment["unknown"])
    }

    @Test
    fun observedRelayIsAddedWithoutReducingDeclaredRedundancy() {
        val write = mapOf("word5" to setOf("wss://yabu", "wss://wired", "wss://kojira"))
        val observed = mapOf("word5" to setOf("wss://nos"))
        val assignment = assignAuthorsToRelays(write.keys, write, observed, relays, redundancy = 2)

        assertEquals(setOf("wss://yabu", "wss://wired", "wss://nos"), assignment["word5"])
    }

    @Test
    fun observedRelayOutsideUsableRelaysIsIgnored() {
        val write = mapOf("a" to setOf("wss://yabu"))
        val observed = mapOf("a" to setOf("wss://gone"))
        val assignment = assignAuthorsToRelays(write.keys, write, observed, relays, redundancy = 2)

        assertEquals(setOf("wss://yabu"), assignment["a"])
    }

    @Test
    fun initialPlanHasOneLanePerRelayAndSamplesEveryoneFirst() {
        val assignment = mapOf("a" to setOf("wss://yabu"), "b" to setOf("wss://yabu", "wss://wired"))
        val everyone = listOf("a", "b")
        val plan = initialOutboxPlan(assignment, relays, sampleAuthors = everyone)

        assertEquals(relays, plan.lanes.keys.toList())
        assertEquals(listOf("a", "b"), plan.lanes.getValue("wss://yabu").authors)
        assertEquals(listOf("b"), plan.lanes.getValue("wss://wired").authors)
        // 担当のいないリレーも、最初のページを全員分取るためにレーンを持つ。
        assertEquals(emptyList(), plan.lanes.getValue("wss://nos").authors)
        assertTrue(plan.lanes.values.all { it.initialAuthors == everyone })
        assertEquals(mapOf("wss://yabu" to listOf("a", "b"), "wss://wired" to listOf("b")), plan.authorsByRelay())

        val withoutSampling = plan.withoutInitialSampling()
        assertEquals(setOf("wss://yabu", "wss://wired"), withoutSampling.lanes.keys)
        assertTrue(withoutSampling.lanes.values.all { it.initialAuthors == null })
    }

    @Test
    fun failedRelayAuthorsAreMovedToANewLaneWithoutChangingExistingLanes() {
        val write = mapOf(
            "a" to setOf("wss://yabu", "wss://wired", "wss://kojira"),
            "b" to setOf("wss://wired", "wss://kojira"),
        )
        val first = assignAuthorsToRelays(write.keys, write, emptyMap(), relays, redundancy = 2)
        val plan = initialOutboxPlan(first, relays)
        assertEquals(setOf("wss://wired", "wss://kojira"), plan.relaysOf("a"))
        assertEquals(setOf("wss://wired", "wss://kojira"), plan.relaysOf("b"))

        // wired が落ちた。
        val usable = relays - "wss://wired"
        val reassigned = assignAuthorsToRelays(write.keys, write, emptyMap(), usable, redundancy = 2)
        val extended = extendOutboxPlan(plan, reassigned, emptyMap(), usable)

        plan.lanes.forEach { (key, lane) -> assertEquals(lane, extended.lanes[key]) }
        assertEquals(FeedRelayLane("wss://yabu", authors = listOf("a")), extended.lanes["wss://yabu"])
        // b は kojira を既に持ち、宣言した残りは落ちた wired だけなので、足すものはない。
        assertEquals(setOf("wss://wired", "wss://kojira"), extended.relaysOf("b"))

        // 同じリレーに2本目のレーンを足すときは、別のキーにする。
        val more = extendOutboxPlan(extended, mapOf("b" to setOf("wss://yabu", "wss://kojira", "wss://nos")), emptyMap(), usable)
        assertEquals(FeedRelayLane("wss://yabu", authors = listOf("b")), more.lanes["wss://yabu#1"])
    }

    @Test
    fun extendingWithNothingMissingKeepsThePlan() {
        val write = mapOf("a" to setOf("wss://yabu", "wss://wired"))
        val assignment = assignAuthorsToRelays(write.keys, write, emptyMap(), relays, redundancy = 2)
        val plan = initialOutboxPlan(assignment, relays)

        assertEquals(plan, extendOutboxPlan(plan, assignment, emptyMap(), relays))
    }

    @Test
    fun observedRelayIsAddedEvenWhenRedundancyIsMet() {
        val write = mapOf("word5" to setOf("wss://yabu", "wss://wired"))
        val plan = initialOutboxPlan(assignAuthorsToRelays(write.keys, write, emptyMap(), relays, 2), relays)
        val observed = mapOf("word5" to setOf("wss://nos"))
        val reassigned = assignAuthorsToRelays(write.keys, write, observed, relays, 2)

        val extended = extendOutboxPlan(plan, reassigned, observed, relays)

        assertEquals(FeedRelayLane("wss://nos", authors = listOf("word5")), extended.lanes["wss://nos"])
    }

    @Test
    fun undeclaredRelayIsLearnedWhenEveryAssignedRelayLookedAndMissedIt() {
        val plan = OutboxPlan(
            mapOf(
                "wss://yabu" to FeedRelayLane("wss://yabu", authors = listOf("word5", "other")),
                "wss://wired" to FeedRelayLane("wss://wired", authors = listOf("word5")),
                "wss://nos" to FeedRelayLane("wss://nos", authors = emptyList()),
            ),
        )
        val samples = mapOf(
            "wss://yabu" to InitialPageSample(listOf(event("o1", "other", 900)), coveredSince = 800),
            "wss://wired" to InitialPageSample(emptyList(), coveredSince = Long.MIN_VALUE),
            "wss://nos" to InitialPageSample(listOf(event("w1", "word5", 850)), coveredSince = 700),
        )

        assertEquals(mapOf("word5" to "wss://nos"), findUndeclaredRelays(samples, plan, relays))
    }

    @Test
    fun postOlderThanAnAssignedRelaysFirstPageIsNotLearned() {
        val plan = OutboxPlan(
            mapOf(
                "wss://yabu" to FeedRelayLane("wss://yabu", authors = listOf("a")),
                "wss://nos" to FeedRelayLane("wss://nos", authors = emptyList()),
            ),
        )
        val samples = mapOf(
            // yabu の最初のページは 800 までしか遡っていない。700 の投稿は 2 ページ目にあるかもしれない。
            "wss://yabu" to InitialPageSample(emptyList(), coveredSince = 800),
            "wss://nos" to InitialPageSample(listOf(event("x", "a", 700)), coveredSince = 600),
        )

        assertEquals(emptyMap(), findUndeclaredRelays(samples, plan, relays))
    }

    @Test
    fun postAlsoOnAnAssignedRelayOrAssignedRelayNotAnsweredIsNotLearned() {
        val plan = OutboxPlan(
            mapOf(
                "wss://yabu" to FeedRelayLane("wss://yabu", authors = listOf("a", "b")),
                "wss://wired" to FeedRelayLane("wss://wired", authors = listOf("b")),
                "wss://nos" to FeedRelayLane("wss://nos", authors = emptyList()),
            ),
        )
        val shared = event("s", "a", 900)
        val samples = mapOf(
            "wss://yabu" to InitialPageSample(listOf(shared), coveredSince = Long.MIN_VALUE),
            // wired は最初のページをまだ返していない。b の投稿が wired にあるかは分からない。
            "wss://nos" to InitialPageSample(listOf(shared, event("b1", "b", 950)), coveredSince = Long.MIN_VALUE),
        )

        assertEquals(emptyMap(), findUndeclaredRelays(samples, plan, relays))
    }

    private fun event(id: String, pubkey: String, createdAt: Long) = NostrEvent(
        id = id,
        pubkey = pubkey,
        createdAt = createdAt,
        kind = 1,
        tags = emptyList(),
        content = id,
        sig = "sig",
    )
}
