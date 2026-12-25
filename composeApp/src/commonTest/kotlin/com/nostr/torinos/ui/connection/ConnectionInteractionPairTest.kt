package com.nostr.torinos.ui.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectionInteractionPairTest {
    private val me = "me"
    private val alice = "alice"
    private val bob = "bob"

    @Test
    fun someoneOnMyMapOpensOurInteractions() {
        assertEquals(InteractionPair(subject = me, other = bob), connectionInteractionPair(selected = bob, root = me, account = me))
    }

    @Test
    fun someoneOnAnotherPersonsMapOpensTheirInteractionsWithTheCenter() {
        assertEquals(InteractionPair(subject = alice, other = bob), connectionInteractionPair(selected = bob, root = alice, account = me))
    }

    @Test
    fun theCenterOfAnotherPersonsMapOpensTheirInteractionsWithMe() {
        assertEquals(InteractionPair(subject = me, other = alice), connectionInteractionPair(selected = alice, root = alice, account = me))
    }

    @Test
    fun meOnAnotherPersonsMapOpensMyInteractionsWithTheCenter() {
        assertEquals(InteractionPair(subject = me, other = alice), connectionInteractionPair(selected = me, root = alice, account = me))
    }

    @Test
    fun nothingForTheCenterOfMyOwnMap() {
        assertNull(connectionInteractionPair(selected = me, root = me, account = me))
    }

    @Test
    fun withoutAnAccountOnlyPairsWithTheCenter() {
        assertEquals(InteractionPair(subject = alice, other = bob), connectionInteractionPair(selected = bob, root = alice, account = null))
        assertNull(connectionInteractionPair(selected = alice, root = alice, account = null))
    }
}
