package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals

class TextLinksTest {
    private val npub = "npub1nl8kt3ww0dc53t8023up58scxrhjua3e24ppzjuex56h3jl3zndqfzmkhu"

    @Test
    fun findsLinksInOrderWithoutOverlap() {
        val text = "見て https://njump.me/$npub と nostr:$npub と (buzz://channel/abc) #tag"
        val links = findTextLinks(text, hashtags = true)
        assertEquals(
            listOf("Uri", "Profile", "Group", "Hashtag"),
            links.map { it::class.simpleName },
        )
        assertEquals("https://njump.me/$npub", (links[0] as TextLink.Uri).uri)
        assertEquals(npub, (links[1] as TextLink.Profile).npub)
        assertEquals("buzz://channel/abc", (links[2] as TextLink.Group).uri)
    }

    @Test
    fun nprofileAndProfileNaddrBecomeProfileLinks() {
        val pubkey = "1".repeat(64)
        val nprofile = com.nostr.torinos.crypto.Bech32.encode(
            "nprofile",
            byteArrayOf(0, 32) + ByteArray(32) { 0x11 },
        )
        val naddr = encodeNaddr(0, pubkey, "")
        val text = "nostr:$nprofile と nostr:$naddr"
        val links = findTextLinks(text)
        assertEquals(listOf("Profile", "Profile"), links.map { it::class.simpleName })
        assertEquals(listOf(pubkey, pubkey), links.map { (it as TextLink.Profile).pubkey })
        assertEquals("nostr:$nprofile", text.substring(links[0].start, links[0].endExclusive))
        assertEquals("nostr:$naddr", text.substring(links[1].start, links[1].endExclusive))
    }

    @Test
    fun otherNaddrBecomesAddressLink() {
        val pubkey = "1".repeat(64)
        val live = encodeNaddr(30311, pubkey, "stream")
        val calendar = encodeNaddr(31923, pubkey, "event")
        val text = "配信中 nostr:$live と $calendar。"
        val links = findTextLinks(text)
        assertEquals(listOf("Address", "Address"), links.map { it::class.simpleName })
        val first = links[0] as TextLink.Address
        assertEquals("nostr:$live", text.substring(first.start, first.endExclusive))
        assertEquals(live, first.naddr)
        assertEquals(30311, first.kind)
        val second = links[1] as TextLink.Address
        assertEquals(calendar, text.substring(second.start, second.endExclusive))
        assertEquals(31923, second.kind)
    }

    @Test
    fun addressLinkSkipsProfilesArticlesAndBrokenOnes() {
        val pubkey = "1".repeat(64)
        val profile = encodeNaddr(0, pubkey, "")
        val article = encodeNaddr(30023, pubkey, "a")
        val links = findTextLinks("nostr:$profile nostr:$article naddr1qqqqqq")
        // kind 0 は人へのリンク、記事は本文から外して記事カードで出すので、ここでは拾わない。
        assertEquals(listOf("Profile"), links.map { it::class.simpleName })
        assertEquals(emptyList(), findTextLinks("nostr:" + encodeNaddr(30311, pubkey, "s"), addresses = false))
    }

    @Test
    fun groupNaddrStaysGroupLink() {
        val group = encodeNaddr(39000, "2".repeat(64), "g", listOf("wss://groups.example.com"))
        val links = findTextLinks("nostr:$group")
        assertEquals(listOf("Group"), links.map { it::class.simpleName })
    }

    @Test
    fun addressLinkLabels() {
        assertEquals("📺 ライブ配信", addressLinkLabel(30311))
        assertEquals("📅 予定", addressLinkLabel(31922))
        assertEquals("📅 予定", addressLinkLabel(31923))
        assertEquals("😀 絵文字セット", addressLinkLabel(30030))
        assertEquals("🎬 動画", addressLinkLabel(34236))
        assertEquals("📋 リスト", addressLinkLabel(30003))
        assertEquals("📎 Nostr のデータ（kind 30078）", addressLinkLabel(30078))
    }

    @Test
    fun emojiSetOpensInAppOthersOpenNjump() {
        val pubkey = "1".repeat(64)
        val emoji = encodeNaddr(30030, pubkey, "cats")
        assertEquals(
            AddressLinkTarget.EmojiSet(com.nostr.torinos.emoji.EmojiSetAddress(pubkey, "cats")),
            addressLinkTarget(emoji, addressLinkReference(emoji)!!),
        )
        val live = encodeNaddr(30311, pubkey, "s")
        assertEquals(
            AddressLinkTarget.Web("https://njump.me/$live"),
            addressLinkTarget("nostr:$live", addressLinkReference("nostr:$live")!!),
        )
        // 識別子の空な絵文字セットはアプリで開けないので Web にする。
        val noId = encodeNaddr(30030, pubkey, "")
        assertEquals(AddressLinkTarget.Web("https://njump.me/$noId"), addressLinkTarget(noId, addressLinkReference(noId)!!))
    }

    @Test
    fun addressLinkReferenceSkipsProfilesAndArticles() {
        val pubkey = "1".repeat(64)
        assertEquals(null, addressLinkReference("nostr:" + encodeNaddr(0, pubkey, "")))
        assertEquals(null, addressLinkReference(encodeNaddr(30023, pubkey, "a")))
        assertEquals(null, addressLinkReference("https://example.com"))
        assertEquals(30311, addressLinkReference("nostr:" + encodeNaddr(30311, pubkey, "s"))?.kind)
    }

    @Test
    fun optionsTurnKindsOff() {
        val text = "https://example.com nostr:$npub buzz://channel/abc #tag"
        assertEquals(emptyList(), findTextLinks(text, web = false, profiles = false, groups = false, hashtags = false, addresses = false))
    }

    @Test
    fun labels() {
        assertEquals("💬 Buzz のメッセージ", groupLinkLabel("buzz://message?channel=a&id=b"))
        assertEquals("💬 チャンネルへのリンク", groupLinkLabel("nostr:naddr1xyz"))
        assertEquals("@アリス", profileLinkLabel("0123456789abcdef0123", "アリス"))
        assertEquals("@01234567…cdef0123", profileLinkLabel("0123456789abcdef0123", " "))
        assertEquals(true, isGroupLinkUri("buzz://channel/abc"))
        assertEquals(false, isGroupLinkUri("buzz://channel/abc と"))
        assertEquals(false, isGroupLinkUri("https://example.com"))
    }

    @Test
    fun buzzChannelLinkUsesChannelNameWhenKnown() {
        val names = mapOf("6405dd9c-0bb0-44cc-bcc7-2a027c380794" to "timeline")
        assertEquals("#timeline", groupLinkLabel("buzz://channel/6405dd9c-0bb0-44cc-bcc7-2a027c380794") { names[it] })
        assertEquals("💬 Buzz のメッセージ", groupLinkLabel("buzz://channel/unknown") { names[it] })
        // メッセージへのリンクはチャンネル名にしない。
        assertEquals("💬 Buzz のメッセージ", groupLinkLabel("buzz://message?channel=6405dd9c-0bb0-44cc-bcc7-2a027c380794&id=" + "a".repeat(64)) { names[it] })
    }

    @Test
    fun linkedBuzzChannelsFindsBareAndMarkdownLinks() {
        val text = "[ch](buzz://channel/abc) と buzz://channel/def。 buzz://channel/abc buzz://message?channel=ghi&id=" + "a".repeat(64)
        assertEquals(listOf("abc", "def"), com.nostr.torinos.chat.linkedBuzzChannels(text))
    }
}
