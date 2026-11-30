package com.nostr.torinos.emoji

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** docs/recent-emoji-from-reactions-design.md「取得」。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecentReactionSyncTest {
    private val pubkey = "f".repeat(64)
    private val other = "a".repeat(64)
    private val cat = CustomEmoji("cat", "https://example.com/cat.png")

    @Test
    fun firstFetchHasNoSinceAndMergesReactions() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.transport.events = listOf(
            reaction("1", 1_000, "👍"),
            reaction("2", 2_000, ":cat:", listOf(listOf("emoji", "cat", cat.imageUrl))),
            reaction("3", 3_000, "+"),
        )

        env.sync.start()
        env.settle()

        assertEquals(listOf<Long?>(null), env.transport.sinceRequests)
        assertEquals(
            listOf(RecentUse(RecentReaction.Custom(cat), 2_000), RecentUse(RecentReaction.Unicode("👍"), 1_000)),
            env.repository.preferences.value.recentUses,
        )
        assertEquals(3_000, env.repository.preferences.value.reactionsFetchedUntil)
    }

    @Test
    fun nextFetchStartsTenMinutesBeforeTheLatestReaction() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.transport.events = listOf(reaction("1", 5_000, "👍"))
        env.sync.start()
        env.settle()

        env.transport.events = listOf(reaction("1", 5_000, "👍"), reaction("2", 6_000, "🎉"))
        env.sync.refresh()

        assertEquals(listOf(null, 5_000L - 600), env.transport.sinceRequests)
        assertEquals(listOf("🎉", "👍"), env.repository.preferences.value.recent.map { (it as RecentReaction.Unicode).value })
    }

    @Test
    fun failureLeavesLocalListAndCursorUntouched() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.repository.recordUse(RecentReaction.Unicode("👍"))
        env.transport.failure = IllegalStateException("relay down")

        env.sync.start()
        env.settle()

        assertEquals(listOf(RecentUse(RecentReaction.Unicode("👍"), 10_000)), env.repository.preferences.value.recentUses)
        assertNull(env.repository.preferences.value.reactionsFetchedUntil)
    }

    @Test
    fun otherAuthorsAndOtherKindsAreIgnored() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.transport.events = listOf(
            reaction("1", 1_000, "👍", author = other),
            reaction("2", 2_000, "🎉", kind = 1),
        )

        env.sync.start()
        env.settle()

        assertEquals(emptyList(), env.repository.preferences.value.recentUses)
        assertNull(env.repository.preferences.value.reactionsFetchedUntil)
    }

    @Test
    fun futureTimestampDoesNotMoveCursorPastNow() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.transport.events = listOf(reaction("1", 99_999, "👍"))

        env.sync.start()
        env.settle()

        assertEquals(10_000, env.repository.preferences.value.reactionsFetchedUntil)
    }

    @Test
    fun foregroundRefreshWaitsForTheMinimumInterval() = runTest {
        val env = environment(nowSeconds = 10_000)
        env.sync.start()
        env.settle()

        env.sync.onAppForeground()
        env.settle()
        assertEquals(1, env.transport.sinceRequests.size)

        env.clockMillis += RecentReactionSync.REFRESH_MIN_INTERVAL_MS
        env.sync.onAppForeground()
        env.settle()
        assertEquals(2, env.transport.sinceRequests.size)
    }

    private class Environment(
        val scope: TestScope,
        val repository: CustomEmojiRepository,
        val sync: RecentReactionSync,
        val transport: FakeTransport,
    ) {
        var clockMillis = 0L

        fun settle() {
            scope.testScheduler.runCurrent()
        }
    }

    private fun TestScope.environment(nowSeconds: Long): Environment {
        val transport = FakeTransport()
        lateinit var env: Environment
        val repository = CustomEmojiRepository(
            pubkey,
            backgroundScope,
            EmojiPreferencesStorage(FakeStore()),
            nowSeconds = { env.clockMillis / 1_000 },
        )
        val sync = RecentReactionSync(
            pubkey = pubkey,
            repository = repository,
            scope = backgroundScope,
            transport = transport,
            ensureActive = {},
            now = { env.clockMillis },
        )
        env = Environment(this, repository, sync, transport)
        env.clockMillis = nowSeconds * 1_000
        repository.start()
        return env
    }

    private fun reaction(
        id: String,
        createdAt: Long,
        content: String,
        tags: List<List<String>> = emptyList(),
        author: String = pubkey,
        kind: Int = 7,
    ) = NostrEvent(id, author, createdAt, kind, listOf(listOf("e", "e".repeat(64))) + tags, content, "sig")

    private class FakeTransport : RecentReactionTransport {
        var events: List<NostrEvent> = emptyList()
        var failure: Throwable? = null
        val sinceRequests = mutableListOf<Long?>()

        override suspend fun awaitRelaysLoaded() = Unit
        override suspend fun fetchOwnReactions(pubkey: String, since: Long?): List<NostrEvent> {
            sinceRequests += since
            failure?.let { throw it }
            return events.filter { since == null || it.createdAt >= since }
        }
    }

    private class FakeStore : EmojiKeyValueStore {
        val values = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
