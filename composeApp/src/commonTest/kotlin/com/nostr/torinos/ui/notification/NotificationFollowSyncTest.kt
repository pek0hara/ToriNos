package com.nostr.torinos.ui.notification

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NotificationFollowSyncTest {
    @Test
    fun followSyncSince_isNullWithoutStoredFollowerList() {
        assertNull(followSyncSince(hasStoredFollowerList = false, lastSyncedAt = 1_000_000L, now = NOW))
    }

    @Test
    fun followSyncSince_isNullWithoutLastSyncTime() {
        assertNull(followSyncSince(hasStoredFollowerList = true, lastSyncedAt = null, now = NOW))
    }

    @Test
    fun followSyncSince_subtractsOverlapFromLastSync() {
        // 重ね取りは1時間。kind 3 は1件が大きいので、届き遅れ・時計ずれの吸収はこの幅にとどめる。
        assertEquals(
            NOW - 2 * HOUR,
            followSyncSince(hasStoredFollowerList = true, lastSyncedAt = NOW - HOUR, now = NOW),
        )
    }

    @Test
    fun followSyncSince_neverGoesNegative() {
        assertEquals(0L, followSyncSince(hasStoredFollowerList = true, lastSyncedAt = 10L, now = 20L))
    }

    @Test
    fun followSyncSince_doesNotReachBeyondTheMaximumWindow() {
        // 同期位置が18日前で止まっていても、2日より前は取らない。
        assertEquals(
            NOW - 2 * DAY,
            followSyncSince(hasStoredFollowerList = true, lastSyncedAt = NOW - 18 * DAY, now = NOW),
        )
    }

    @Test
    fun followLiveSince_startsShortlyBeforeTheLastCoveredTime() {
        assertEquals(
            NOW - 60 - FOLLOW_LIVE_SKEW_SECONDS,
            followLiveSince(coveredAt = NOW - 60, deltaSince = NOW - 3 * DAY, now = NOW),
        )
    }

    @Test
    fun followLiveSince_usesTheDeltaPositionWhenNothingIsCoveredYet() {
        assertEquals(NOW - 3 * DAY, followLiveSince(coveredAt = null, deltaSince = NOW - 3 * DAY, now = NOW))
    }

    @Test
    fun followLiveSince_withoutAnyPositionStartsNow() {
        assertEquals(NOW - FOLLOW_LIVE_SKEW_SECONDS, followLiveSince(coveredAt = null, deltaSince = null, now = NOW))
    }

    @Test
    fun followFilter_requestsContactListsMentioningOwnPubkey() {
        val filter = followFilter(ownPubkey = "me", limit = 100, since = 123L)
        assertEquals(listOf(3), filter.kinds)
        assertEquals(listOf("me"), filter.pTags)
        assertEquals(123L, filter.since)
        assertEquals(100, filter.limit)
    }

    @Test
    fun followFilter_withoutSinceFetchesLatest() {
        assertNull(followFilter(ownPubkey = "me", limit = 100, since = null).since)
    }

    @Test
    fun initialFollowSync_fetchesMoreWhenBuildingTheBaseline() {
        assertEquals(500, initialFollowSyncLimit(since = null))
        assertEquals(100, initialFollowSyncLimit(since = 123L))
    }

    private companion object {
        const val HOUR = 60 * 60L
        const val DAY = 24 * HOUR
        const val NOW = 1_800_000_000L
    }
}
