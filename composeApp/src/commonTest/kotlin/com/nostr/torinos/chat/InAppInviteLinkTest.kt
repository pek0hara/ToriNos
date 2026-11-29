package com.nostr.torinos.chat

import com.nostr.torinos.model.extractClickableUriMatches
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** アプリの中で押した招待リンクを、ブラウザに渡さずに参加シートで開く（docs/buzz-invite-link-design.md 5.7）。 */
class InAppInviteLinkTest {
    private val buzzCode = "v2.6IzSMuW7S0BcCsIxZuK_XGtSiT0skOMIkMD8J7JBPC0"
    private val buzzInvite = "https://png.communities.buzz.xyz/invite/$buzzCode"
    private val appInvite = "torinos://join?relay=png.communities.buzz.xyz&code=$buzzCode"

    @Test
    fun invitesOpenInApp() {
        assertTrue(isInAppInviteLink(buzzInvite))
        assertTrue(isInAppInviteLink("$buzzInvite/"))
        assertTrue(isInAppInviteLink(appInvite))
        assertTrue(isInAppInviteLink(toriNosInviteLink("wss://png.communities.buzz.xyz", buzzCode)))
        assertTrue(isInAppInviteLink("buzz://join?relay=png.communities.buzz.xyz&code=$buzzCode"))
    }

    @Test
    fun otherLinksStayInBrowser() {
        listOf(
            // 他のサービスの招待は Buzz のコードの形をしていないので、今までどおりブラウザで開く。
            "https://discord.com/invite/abcdef",
            "https://example.com/invite/v2.short",
            "http://png.communities.buzz.xyz/invite/$buzzCode",
            "$buzzInvite?ref=x",
            "https://png.communities.buzz.xyz/",
            "https://pek0hara.github.io/ToriNos/app/",
            "torinos://join?relay=png.communities.buzz.xyz",
            "torinos://import?relay=png.communities.buzz.xyz&code=$buzzCode",
            "buzz://channel/6405dd9c-0bb0-44cc-bcc7-2a027c380794",
            "nostr:$buzzInvite",
        ).forEach { assertFalse(isInAppInviteLink(it), it) }
    }

    @Test
    fun bareAppInviteInTextBecomesLink() {
        val text = "参加はこちら $appInvite 。"
        val match = extractClickableUriMatches(text).single()
        assertEquals(appInvite, match.uri)
        assertEquals(appInvite, text.substring(match.start, match.endExclusive))
        // 招待でない独自スキームはリンクにしない。
        assertTrue(extractClickableUriMatches("torinos://import?x=1").isEmpty())
    }

    @Test
    fun chatAutolinksIncludeInvites() {
        val inlines = listOf(MdInline.Text("A $appInvite B $buzzInvite"))
        assertEquals(
            listOf(
                MdInline.Text("A "),
                MdInline.Link(appInvite, appInvite),
                MdInline.Text(" B "),
                MdInline.Link(buzzInvite, buzzInvite),
            ),
            inlines.withAutolinks(),
        )
    }

    @Test
    fun tappedInviteIsHeldForJoinSheet() {
        val store = PendingInviteStore()
        assertTrue(store.offerInAppLink(buzzInvite, nowMillis = 0))
        assertEquals("png.communities.buzz.xyz", store.invite.value?.host)
        assertEquals(GroupInput.BuzzInvite("wss://png.communities.buzz.xyz", buzzCode), parseGroupInput(store.take(nowMillis = 0)!!))

        assertTrue(store.offerInAppLink(appInvite, nowMillis = 0))
        assertEquals("png.communities.buzz.xyz", store.invite.value?.host)
        store.clear()

        assertFalse(store.offerInAppLink("https://discord.com/invite/abcdef", nowMillis = 0))
        assertEquals(null, store.invite.value)
    }
}
