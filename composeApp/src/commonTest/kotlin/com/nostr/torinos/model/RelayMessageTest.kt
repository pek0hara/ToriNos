package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RelayMessageTest {

    private val zeroId = "0".repeat(64)
    private val dummyEvent = NostrEvent(
        id = zeroId,
        pubkey = zeroId,
        createdAt = 1_700_000_000L,
        kind = 1,
        tags = emptyList(),
        content = "hello",
        sig = "0".repeat(128),
    )

    // ---- parseRelayMessage ----

    @Test
    fun parse_eventMessageWithInvalidSignature_returnsUnknown() {
        val raw = buildRawEventMessage("sub1", dummyEvent)
        val parsed = parseRelayMessage(raw)
        assertIs<RelayMessage.Unknown>(parsed)
        assertEquals(raw, parsed.raw)
    }

    @Test
    fun parse_eoseMessage_returnsEndOfStoredEvents() {
        val parsed = parseRelayMessage("""["EOSE","sub42"]""")
        assertIs<RelayMessage.EndOfStoredEvents>(parsed)
        assertEquals("sub42", parsed.subscriptionId)
    }

    @Test
    fun parse_closedWithMessage_returnsClosedWithMessage() {
        val parsed = parseRelayMessage("""["CLOSED","sub1","auth-required: please authenticate"]""")
        assertIs<RelayMessage.Closed>(parsed)
        assertEquals("sub1", parsed.subscriptionId)
        assertEquals("auth-required: please authenticate", parsed.message)
    }

    @Test
    fun parse_closedWithoutMessage_returnsEmptyMessage() {
        val parsed = parseRelayMessage("""["CLOSED","sub1"]""")
        assertIs<RelayMessage.Closed>(parsed)
        assertEquals("", parsed.message)
    }

    @Test
    fun parse_noticeMessage_returnsNotice() {
        val parsed = parseRelayMessage("""["NOTICE","server restarting"]""")
        assertIs<RelayMessage.Notice>(parsed)
        assertEquals("server restarting", parsed.message)
    }

    @Test
    fun parse_acceptedOkMessage_returnsOk() {
        val parsed = parseRelayMessage("""["OK","$zeroId",true,"saved"]""")
        assertIs<RelayMessage.Ok>(parsed)
        assertEquals(zeroId, parsed.eventId)
        assertTrue(parsed.accepted)
        assertEquals("saved", parsed.message)
    }

    @Test
    fun parse_rejectedOkMessage_returnsOk() {
        val parsed = parseRelayMessage("""["OK","$zeroId",false,"blocked: unsupported kind"]""")
        assertIs<RelayMessage.Ok>(parsed)
        assertEquals(zeroId, parsed.eventId)
        assertEquals(false, parsed.accepted)
        assertEquals("blocked: unsupported kind", parsed.message)
    }

    @Test
    fun parse_unknownType_returnsUnknown() {
        val raw = """["FUTURE","sub",{"count":3}]"""
        val parsed = parseRelayMessage(raw)
        assertIs<RelayMessage.Unknown>(parsed)
        assertEquals(raw, parsed.raw)
    }

    @Test
    fun parse_authChallenge_returnsAuth() {
        val parsed = parseRelayMessage("""["AUTH","challenge-token"]""")
        assertIs<RelayMessage.Auth>(parsed)
        assertEquals("challenge-token", parsed.challenge)
    }

    @Test
    fun parse_authWithoutStringChallenge_returnsUnknown() {
        assertIs<RelayMessage.Unknown>(parseRelayMessage("""["AUTH"]"""))
        assertIs<RelayMessage.Unknown>(parseRelayMessage("""["AUTH",{"id":"x"}]"""))
    }

    @Test
    fun buildAuthMessage_wrapsSignedEvent() {
        val event = NostrEvent("id1", "pk", 1, 22242, listOf(listOf("challenge", "c")), "", "sig")
        val raw = buildAuthMessage(event)
        assertTrue(raw.startsWith("""["AUTH",{"""), raw)
        assertTrue(""""kind":22242""" in raw, raw)
    }

    @Test
    fun parse_invalidJson_returnsUnknown() {
        val raw = "not json at all"
        val parsed = parseRelayMessage(raw)
        assertIs<RelayMessage.Unknown>(parsed)
        assertEquals(raw, parsed.raw)
    }

    @Test
    fun parse_emptyArray_returnsUnknown() {
        val raw = "[]"
        val parsed = parseRelayMessage(raw)
        assertIs<RelayMessage.Unknown>(parsed)
    }

    // ---- buildEventMessage ----

    @Test
    fun buildEventMessage_startsWithEventKeyword() {
        val msg = buildEventMessage(dummyEvent)
        assertTrue(msg.startsWith("""["EVENT","""))
    }

    @Test
    fun buildEventMessage_containsEventId() {
        val msg = buildEventMessage(dummyEvent)
        assertTrue(msg.contains(dummyEvent.id))
    }

    @Test
    fun buildEventMessage_roundTripsContent() {
        val event = dummyEvent.copy(content = "special \"quoted\" content")
        val msg = buildEventMessage(event)
        assertTrue(msg.contains("special"))
    }

    // ---- helper ----

    private fun buildRawEventMessage(subId: String, event: NostrEvent): String {
        // buildEventMessage produces ["EVENT", <event>]; we need ["EVENT", "<subId>", <event>]
        val eventJson = buildEventMessage(event)
        val eventObject = eventJson
            .removePrefix("[\"EVENT\",")
            .trimEnd(']')
            .trim()
        return """["EVENT","$subId",$eventObject]"""
    }

    @Test
    fun parsesCountResponse() {
        assertEquals(RelayMessage.Count("c1", 42893), parseRelayMessage("""["COUNT","c1",{"count":42893}]"""))
        assertTrue(parseRelayMessage("""["COUNT","c1",{"count":-1}]""") is RelayMessage.Unknown)
        assertTrue(parseRelayMessage("""["COUNT","c1",{}]""") is RelayMessage.Unknown)
    }

    @Test
    fun buildsCountRequestWithoutEmptyFields() {
        assertEquals(
            """["COUNT","c1",{"kinds":[3],"#p":["me"]}]""",
            buildCountMessage("c1", NostrFilter(kinds = listOf(3), pTags = listOf("me"))),
        )
    }
}
