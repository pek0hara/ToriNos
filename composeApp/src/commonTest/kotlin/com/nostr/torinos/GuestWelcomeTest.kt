package com.nostr.torinos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GuestWelcomeTest {
    @Test
    fun showsStartRightAfterAcceptingAgeWithoutAccount() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationAccepted)

        assertEquals(
            GuestWelcomeKind.Start,
            request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false),
        )
    }

    @Test
    fun doesNotShowWhenAgeVerificationWasAlreadySaved() {
        // 保存済みの答えを読み込んだだけでは onAgeVerificationAnswered を呼ばない。
        val request = GuestWelcomeRequest()

        assertNull(request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false))
    }

    @Test
    fun doesNotShowForUnder13OrRetry() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationBlocked)
        assertNull(request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false))
        request.onAgeVerificationAnswered(null)
        assertNull(request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false))
    }

    @Test
    fun showsAgainAfterRetryingAndAccepting() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationBlocked)
        request.onAgeVerificationAnswered(null)
        request.onAgeVerificationAnswered(AgeVerificationAccepted)

        assertEquals(
            GuestWelcomeKind.Start,
            request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false),
        )
    }

    @Test
    fun doesNotShowWhenLoggedIn() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationAccepted)

        assertNull(request.kindToShow(ownPubkey = "pubkey", hasPendingInvite = false, hasSavedAccounts = true))
    }

    @Test
    fun doesNotShowWhileInviteIsPending() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationAccepted)

        assertNull(request.kindToShow(ownPubkey = null, hasPendingInvite = true, hasSavedAccounts = false))
    }

    @Test
    fun welcomesBackWhenLoggedOutAccountsRemain() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationAccepted)

        assertEquals(
            GuestWelcomeKind.WelcomeBack,
            request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = true),
        )
    }

    @Test
    fun showsOnlyOnceAfterConsumed() {
        val request = GuestWelcomeRequest()
        request.onAgeVerificationAnswered(AgeVerificationAccepted)
        request.consume()

        assertNull(request.kindToShow(ownPubkey = null, hasPendingInvite = false, hasSavedAccounts = false))
    }

    @Test
    fun openingLoginFromWelcomeDoesNotQueueAnAction() {
        val coordinator = ComposerCoordinator(PendingComposerRequestHolder())
        coordinator.pendingKeyAction = PendingKeyAction.NewPost

        coordinator.openLogin()

        assertEquals(true, coordinator.showKeySetup)
        assertNull(coordinator.pendingKeyAction)
    }
}
