package com.nostr.torinos.ui.connection

import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionPreviewTest {
    @Test
    fun takesTheTopThreeInOrder() {
        assertEquals(listOf("a", "b", "c"), connectionPreview(listOf("a", "b", "c", "d"), subject = "me"))
    }

    @Test
    fun leavesOutTheSubjectAndMutedPeople() {
        assertEquals(
            listOf("a", "c", "e"),
            connectionPreview(listOf("me", "a", "b", "c", "d", "e"), subject = "me", muted = setOf("b", "d")),
        )
    }

    @Test
    fun fewerPeopleGiveAShorterList() {
        assertEquals(listOf("a"), connectionPreview(listOf("a"), subject = "me"))
        assertEquals(emptyList(), connectionPreview(emptyList(), subject = "me"))
    }

    @Test
    fun leavesOutBots() {
        assertEquals(listOf("a", "c", "d"), connectionPreview(listOf("a", "b", "c", "d"), subject = "me", bots = setOf("b")))
    }
}
