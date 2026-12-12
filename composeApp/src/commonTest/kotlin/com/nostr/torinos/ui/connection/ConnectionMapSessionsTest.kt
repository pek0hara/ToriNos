package com.nostr.torinos.ui.connection

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ConnectionMapSessionsTest {
    private val created = mutableListOf<ConnectionMapSession>()

    private fun create(root: String): () -> ConnectionMapSession = {
        val scope = CoroutineScope(Job())
        ConnectionMapSession(
            root = root,
            scope = scope,
            controller = ConnectionMapController(root, scope, { emptyFlow() }, {}, MutableStateFlow(emptySet())),
        ).also { created += it }
    }

    @AfterTest
    fun tearDown() = ConnectionMapSessions.clear()

    @Test
    fun sameRootKeepsTheMapAcrossLeavingTheScreen() {
        val first = ConnectionMapSessions.obtain("me", create("me"))
        first.zoom = 2f
        val again = ConnectionMapSessions.obtain("me", create("me"))
        assertSame(first, again)
        assertTrue(again.zoom == 2f)
        assertTrue(created.size == 1)
    }

    @Test
    fun closingDropsTheMapAndStopsItsWork() {
        val first = ConnectionMapSessions.obtain("me", create("me"))
        ConnectionMapSessions.close("me")
        assertFalse(first.scope.coroutineContext[Job]!!.isActive)
        assertNotSame(first, ConnectionMapSessions.obtain("me", create("me")))
    }

    @Test
    fun anotherRootReplacesTheOldMap() {
        val mine = ConnectionMapSessions.obtain("me", create("me"))
        val other = ConnectionMapSessions.obtain("other", create("other"))
        assertNotSame(mine, other)
        assertFalse(mine.scope.coroutineContext[Job]!!.isActive)
    }
}
