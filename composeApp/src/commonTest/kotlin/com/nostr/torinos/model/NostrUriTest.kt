package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NostrUriTest {

    private val zeroId = "0".repeat(64)
    private val zeroBytes = ByteArray(32)

    // ---- extractNostrEventReferences ----

    @Test
    fun extract_noteUri_returnsEventId() {
        val noteId = "a".repeat(64)
        val noteBytes = ByteArray(32) { 0xAA.toByte() }
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", noteBytes)
        val refs = extractNostrEventReferences("nostr:$note1")
        assertEquals(1, refs.size)
        assertEquals(noteId, refs[0].eventId)
    }

    @Test
    fun extract_multipleUris_returnsAll() {
        val bytes1 = ByteArray(32) { 0x01 }
        val bytes2 = ByteArray(32) { 0x02 }
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", bytes1)
        val note2 = com.nostr.torinos.crypto.Bech32.encode("note", bytes2)
        val text = "hello nostr:$note1 world nostr:$note2"
        val refs = extractNostrEventReferences(text)
        assertEquals(2, refs.size)
    }

    @Test
    fun extract_duplicateUri_deduplicates() {
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        val text = "nostr:$note1 nostr:$note1"
        val refs = extractNostrEventReferences(text)
        assertEquals(1, refs.size)
    }

    @Test
    fun extract_noUri_returnsEmpty() {
        val refs = extractNostrEventReferences("plain text with no nostr uris")
        assertTrue(refs.isEmpty())
    }

    @Test
    fun extract_unknownHrp_returnsEmpty() {
        val encoded = com.nostr.torinos.crypto.Bech32.encode("naddr", zeroBytes)
        val refs = extractNostrEventReferences("nostr:$encoded")
        assertTrue(refs.isEmpty())
    }

    // ---- stripNostrEventUris ----

    @Test
    fun strip_removesNoteUri() {
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        val result = stripNostrEventUris("hello nostr:$note1 world")
        assertTrue("nostr:" !in result)
        assertTrue(result.contains("hello") && result.contains("world"))
    }

    @Test
    fun strip_leavesUnknownHrpIntact() {
        val encoded = com.nostr.torinos.crypto.Bech32.encode("naddr", zeroBytes)
        val text = "nostr:$encoded"
        val result = stripNostrEventUris(text)
        assertTrue(result.contains("nostr:"))
    }

    // ---- decodeNostrEventReference ----

    @Test
    fun decode_noteHrp_returnsEventId() {
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        val ref = decodeNostrEventReference(note1)
        assertEquals(zeroId, ref?.eventId)
        assertTrue(ref!!.relayUrls.isEmpty())
        assertNull(ref.authorPubkey)
    }

    @Test
    fun decode_neventWithEventId_returnsEventId() {
        // TLV: type=0, length=32, value=32 zero bytes
        val tlv = byteArrayOf(0x00, 0x20) + zeroBytes
        val nevent = com.nostr.torinos.crypto.Bech32.encode("nevent", tlv)
        val ref = decodeNostrEventReference(nevent)
        assertEquals(zeroId, ref?.eventId)
    }

    @Test
    fun decode_neventWithRelay_returnsRelayUrl() {
        val relay = "wss://relay.example.com"
        val relayBytes = relay.encodeToByteArray()
        // type=0 (eventId), type=1 (relay)
        val tlv = byteArrayOf(0x00, 0x20) + zeroBytes +
                byteArrayOf(0x01, relayBytes.size.toByte()) + relayBytes
        val nevent = com.nostr.torinos.crypto.Bech32.encode("nevent", tlv)
        val ref = decodeNostrEventReference(nevent)
        assertEquals(listOf(relay), ref?.relayUrls)
    }

    @Test
    fun decode_neventWithAuthor_returnsAuthorPubkey() {
        val authorBytes = ByteArray(32) { 0xFF.toByte() }
        val tlv = byteArrayOf(0x00, 0x20) + zeroBytes +
                byteArrayOf(0x02, 0x20) + authorBytes
        val nevent = com.nostr.torinos.crypto.Bech32.encode("nevent", tlv)
        val ref = decodeNostrEventReference(nevent)
        assertEquals("ff".repeat(32), ref?.authorPubkey)
    }

    @Test
    fun encodeNevent_withAuthor_returnsDecodableNevent() {
        val authorPubkey = "f".repeat(64)
        val nevent = encodeNevent(eventId = zeroId, authorPubkey = authorPubkey)
        assertTrue(nevent.startsWith("nevent1"))

        val ref = decodeNostrEventReference(nevent)
        assertEquals(zeroId, ref?.eventId)
        assertEquals(authorPubkey, ref?.authorPubkey)
    }

    @Test
    fun encodeNaddr_matchesNip19Tlv() {
        // @scure/base で同じ TLV を bech32 にした値。
        assertEquals(
            "naddr1qq9hgmmjd9hx7uedv93xxqgdwaehxw309aukzcn49ekk2q3q0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqxpqqqp65w9kslpc",
            encodeNaddr(
                kind = 30023,
                pubkey = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
                identifier = "torinos-abc",
                relayUrls = listOf("wss://yabu.me"),
            ),
        )
    }

    @Test
    fun decodeNaddr_roundTripsAndIsFoundInText() {
        val pubkey = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        val naddr = encodeNaddr(30023, pubkey, "torinos-abc", listOf("wss://yabu.me"))

        assertEquals(NostrAddressReference(30023, pubkey, "torinos-abc", listOf("wss://yabu.me")), decodeNaddr(naddr))
        assertEquals(
            listOf("30023:$pubkey:torinos-abc"),
            extractNostrAddressReferences("見て nostr:$naddr と $naddr").map { it.address },
        )
        // naddr はイベント参照ではないので、nevent の抽出には含めない。
        assertTrue(extractNostrEventReferences("nostr:$naddr").isEmpty())
        assertNull(decodeNaddr(encodeNevent(zeroId)))
    }

    @Test
    fun decode_unknownHrp_returnsNull() {
        val encoded = com.nostr.torinos.crypto.Bech32.encode("npub", zeroBytes)
        assertNull(decodeNostrEventReference(encoded))
    }

    @Test
    fun decodeNpub_validNpub_returnsPubkey() {
        val npub = com.nostr.torinos.crypto.Bech32.encode("npub", zeroBytes)
        assertEquals(zeroId, decodeNpub(npub))
    }

    @Test
    fun decodeNpub_invalidHrp_returnsNull() {
        val note = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        assertNull(decodeNpub(note))
    }

    @Test
    fun extractNpubReferences_validNpub_returnsProfileReference() {
        val npub = com.nostr.torinos.crypto.Bech32.encode("npub", zeroBytes)
        val refs = extractNpubReferences("hello $npub")
        assertEquals(1, refs.size)
        assertEquals(npub, refs[0].npub)
        assertEquals(zeroId, refs[0].pubkey)
    }

    @Test
    fun extractNpubReferences_nprofile_returnsPubkeyAndWholeRange() {
        // Amethyst などが書くメンション。リレーの TLV が付いている。
        val nprofile = "nprofile1qqsfahefvf3dcf9r702xp3lku3tts5evgycqvu4kmupcna9zzsh88ggpr9mhxue69uhhyetvv9ujucn0wd68ytn0dekxjmn99uq3vamnwvaz7tmjv4kxz7fwdehhxarj9ehx2ap0qy2hwumn8ghj7un9d3shjtnyv9kh2uewd9hj73x5xqv"
        val pubkey = "9edf296262dc24a3f3d460c7f6e456b8532c41300672b6df0389f4a2142e73a1"
        val text = "cc nostr:$nprofile さん"
        val refs = extractNpubReferences(text)
        assertEquals(1, refs.size)
        assertEquals(pubkey, refs[0].pubkey)
        assertEquals(com.nostr.torinos.crypto.hexToNpub(pubkey), refs[0].npub)
        assertEquals("nostr:$nprofile", text.substring(refs[0].start, refs[0].endExclusive))
    }

    @Test
    fun extractNpubReferences_kind0Naddr_returnsPubkey() {
        // lumilumi が書くプロフィールへの naddr。kind 0、識別子は空文字（NIP-19 どおり）。
        val naddr = "naddr1qvzqqqqqqqpzqv33pxtldvmmdntqhv269r56zjadmhalpp660h3yc6gj8gxpuexvqyfhwue69uhnzv3h9cczuvpwxyarwdehxuqqq799qhr"
        val text = "nostr:$naddr"
        val refs = extractNpubReferences(text)
        assertEquals(1, refs.size)
        assertEquals("32310997f6b37b6cd60bb15a28e9a14badddfbf0875a7de24c69123a0c1e64cc", refs[0].pubkey)
        assertEquals("npub1xgcsn9lkkdake4stk9dz36dpfwkam7lssad8mcjvdyfr5rq7vnxqq2sgy4", refs[0].npub)
        assertEquals(0, refs[0].start)
        assertEquals(text.length, refs[0].endExclusive)
    }

    @Test
    fun extractNpubReferences_otherNaddrAndEvents_areNotProfiles() {
        val article = encodeNaddr(NIP23_ARTICLE_KIND, zeroId, "a")
        val live = encodeNaddr(30311, zeroId, "b")
        val nevent = encodeNevent(zeroId, authorPubkey = zeroId)
        assertTrue(extractNpubReferences("nostr:$article nostr:$live nostr:$nevent").isEmpty())
    }

    @Test
    fun extractNpubReferences_mixed_keepsTextOrder() {
        val npub = com.nostr.torinos.crypto.Bech32.encode("npub", zeroBytes)
        val naddr = encodeNaddr(0, "1".repeat(64), "")
        val refs = extractNpubReferences("$naddr と nostr:$npub")
        assertEquals(listOf("1".repeat(64), zeroId), refs.map { it.pubkey })
    }

    @Test
    fun decode_invalidBech32_returnsNull() {
        assertNull(decodeNostrEventReference("not-bech32-at-all"))
    }

    // ---- quotedEventIds ----

    @Test
    fun quotedEventIds_fromQTag_returnsId() {
        val event = makeEvent(
            tags = listOf(listOf("q", "aabbcc")),
            content = "",
        )
        assertEquals(listOf("aabbcc"), quotedEventIds(event))
    }

    @Test
    fun quotedEventIds_fromUriInContent_returnsId() {
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        val event = makeEvent(tags = emptyList(), content = "see nostr:$note1")
        assertEquals(listOf(zeroId), quotedEventIds(event))
    }

    @Test
    fun quotedEventIds_deduplicatesAcrossSources() {
        val note1 = com.nostr.torinos.crypto.Bech32.encode("note", zeroBytes)
        val event = makeEvent(
            tags = listOf(listOf("q", zeroId)),
            content = "nostr:$note1",
        )
        assertEquals(1, quotedEventIds(event).size)
    }

    @Test
    fun replyTargetId_kind1MentionOnlyQuoteIsNotAReply() {
        // 短歌 bot などが引用を `mention` の印つき e タグで書く。返信ではない。
        val event = makeEvent(tags = listOf(listOf("e", "quoted", "", "mention")), content = "quote")
        assertNull(event.replyTargetId())
    }

    @Test
    fun replyTargetId_kind1DirectReplyToRootIgnoresMentions() {
        // NIP-10: ルートへの直接の返信は `root` の印だけを持つ。
        val event = makeEvent(
            tags = listOf(listOf("e", "root", "", "root"), listOf("e", "quoted", "", "mention")),
            content = "reply",
        )
        assertEquals("root", event.replyTargetId())
    }

    @Test
    fun replyTargetId_kind1PrefersReplyMarker() {
        val event = makeEvent(
            tags = listOf(
                listOf("e", "root", "", "root"),
                listOf("e", "parent", "", "reply"),
                listOf("e", "quoted", "", "mention"),
            ),
            content = "reply",
        )
        assertEquals("parent", event.replyTargetId())
    }

    @Test
    fun replyTargetId_kind1PositionalUsesLastUnmentionedTag() {
        val event = makeEvent(
            tags = listOf(listOf("e", "root"), listOf("e", "parent", "wss://r.example/"), listOf("e", "quoted", "", "mention")),
            content = "reply",
        )
        assertEquals("parent", event.replyTargetId())
    }

    @Test
    fun replyTargetId_kind1111UsesParentEventTag() {
        val event = makeEvent(
            tags = listOf(listOf("E", "root"), listOf("e", "parent")),
            content = "reply",
            kind = COMMENT_EVENT_KIND,
        )
        assertEquals("parent", event.replyTargetId())
    }

    @Test
    fun replyTargetId_kind1111FallsBackToRootEventTag() {
        val event = makeEvent(
            tags = listOf(listOf("E", "root"), listOf("K", "1")),
            content = "reply",
            kind = COMMENT_EVENT_KIND,
        )
        assertEquals("root", event.replyTargetId())
    }

    // ---- helpers ----

    private fun makeEvent(tags: List<List<String>>, content: String, kind: Int = 1) = NostrEvent(
        id = zeroId,
        pubkey = zeroId,
        createdAt = 0L,
        kind = kind,
        tags = tags,
        content = content,
        sig = "0".repeat(128),
    )
}
