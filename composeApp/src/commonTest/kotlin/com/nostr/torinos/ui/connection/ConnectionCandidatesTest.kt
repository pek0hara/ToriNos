package com.nostr.torinos.ui.connection

import com.nostr.torinos.model.NostrProfile
import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionCandidatesTest {
    private val me = "me"
    private val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 9, "b" to 8)).graph
    private val ranked = listOf("a" to 9, "b" to 8, "c" to 5, "d" to 2)
    private val profiles = mapOf(
        "a" to NostrProfile(name = "alice"),
        "b" to NostrProfile(name = "bob"),
        "c" to NostrProfile(displayName = "Carol", name = "carol"),
        "d" to NostrProfile(name = "dave", nip05 = "dave@example.com"),
        "f" to NostrProfile(name = "frank"),
        "g" to NostrProfile(name = "alicia"),
        "s" to NostrProfile(name = "alfred"),
    )

    private fun candidates(query: String, search: List<String> = emptyList(), muted: Set<String> = emptySet()) =
        connectionCandidates(
            query = query,
            graph = graph,
            rootRanked = ranked,
            follows = setOf("f", "g", "a"),
            profiles = profiles,
            searchResults = search,
            muted = muted,
        ).map { it.pubkey to it.source }

    @Test
    fun emptyQueryShowsPeopleNotYetOnTheMapByInteractionThenFollows() {
        assertEquals(
            listOf(
                "c" to CandidateSource.Interaction,
                "d" to CandidateSource.Interaction,
                "g" to CandidateSource.Follow,
                "f" to CandidateSource.Follow,
            ),
            candidates(""),
        )
    }

    @Test
    fun queryMatchesNamesAndNip05AndPutsPeopleOnTheMapFirst() {
        assertEquals(
            listOf("a" to CandidateSource.OnMap, "g" to CandidateSource.Follow),
            candidates("ali"),
        )
        assertEquals(listOf("d" to CandidateSource.Interaction), candidates("example"))
        assertEquals(listOf("c" to CandidateSource.Interaction), candidates("CAROL"))
    }

    @Test
    fun relaySearchResultsComeLastWithoutDuplicates() {
        assertEquals(
            listOf("a" to CandidateSource.OnMap, "g" to CandidateSource.Follow, "s" to CandidateSource.Search),
            candidates("al", search = listOf("g", "s", "a")),
        )
    }

    @Test
    fun mutedPeopleAreNotOffered() {
        assertEquals(listOf("a" to CandidateSource.OnMap), candidates("ali", muted = setOf("g")))
    }

    @Test
    fun relaySearchResultIsShownEvenIfTheNameDoesNotContainTheQuery() {
        // リレーの検索は about なども見るので、名前に含まれなくても出す。
        assertEquals(listOf("s" to CandidateSource.Search), candidates("zzz", search = listOf("s")))
    }
}
