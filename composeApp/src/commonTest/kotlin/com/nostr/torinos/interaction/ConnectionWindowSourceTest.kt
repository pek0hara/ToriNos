package com.nostr.torinos.interaction

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionWindowSourceTest {
    @Test
    fun asksForTheLatest500OfEachKindThePersonMade() {
        val filters = connectionWindowFilters("alice")
        assertEquals(
            listOf(listOf(1, COMMENT_KIND), listOf(6, 16), listOf(7)),
            filters.map { it.kinds },
        )
        filters.forEach { filter ->
            assertEquals(listOf("alice"), filter.authors)
            assertEquals(500, filter.limit)
            assertNull(filter.since)
            assertTrue(filter.pTags.isNullOrEmpty())
        }
    }

    @Test
    fun coversEveryInteractionKind() {
        assertEquals(InteractionEventKinds.toSet(), connectionWindowFilters("alice").flatMap { it.kinds.orEmpty() }.toSet())
    }

    private companion object {
        const val COMMENT_KIND = 1111
    }
}
