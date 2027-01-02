package com.banterlore.app

import com.banterlore.app.utils.BadgeInviteUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dashboard Verification Badge + Invite & Win copy/state rules: review
 * states, the monthly Top 5 referral-rewards wording (minimum 5
 * counted invites), per-tier benefits,
 * and display-currency formatting that always charges KES.
 */
class BadgeInviteUiStateTest {

    @Test
    fun approvedHolder_seesAlreadyHaveState() {
        assertEquals("approved", BadgeInviteUiState.badgeReviewState(true, "approved", false))
        assertEquals("approved", BadgeInviteUiState.badgeReviewState(true, null, true))
    }

    @Test
    fun paidOrPendingApplication_isUnderReview() {
        // Identity uploaded but not yet paid: complete payment first;
        // Under review starts once Paystack payment is received.
        assertEquals("awaiting_payment", BadgeInviteUiState.badgeReviewState(false, "pending", false))
        assertEquals("awaiting_payment", BadgeInviteUiState.badgeReviewState(false, "awaiting_payment", false))
        assertEquals("awaiting_payment", BadgeInviteUiState.badgeReviewState(false, "under_review", false))
        assertEquals(
            "under_review",
            BadgeInviteUiState.badgeReviewState(false, "pending", true, "under_review", "wait_for_review")
        )
        assertEquals(
            "needs_new_id",
            BadgeInviteUiState.badgeReviewState(false, "resubmission_required", false, "action_required", "upload_id_again")
        )
        // Paid but identity not yet reviewed: never offer a second payment.
        assertEquals("under_review", BadgeInviteUiState.badgeReviewState(false, null, true))
        assertTrue(
            BadgeInviteUiState.badgeReviewMessage("under_review", "permanent", null)
                .contains("under review")
        )
        assertTrue(
            BadgeInviteUiState.badgeReviewMessage("under_review", "permanent", null)
                .contains("Do not pay again")
        )
    }

    @Test
    fun needsNewIdAndRejected_areClearAndActionable() {
        assertEquals("needs_new_id", BadgeInviteUiState.badgeReviewState(false, "needs_new_id", false))
        assertEquals("needs_new_id", BadgeInviteUiState.badgeReviewState(false, "request_new_id", false))
        assertEquals("rejected", BadgeInviteUiState.badgeReviewState(false, "rejected", false))
        assertEquals("A new ID is needed", BadgeInviteUiState.badgeReviewTitle("needs_new_id"))
        assertTrue(
            BadgeInviteUiState.badgeReviewMessage("rejected", "monthly", "ID photo was blurry")
                .contains("Administrator note: ID photo was blurry")
        )
    }

    @Test
    fun identityApprovedAndNone() {
        assertEquals("identity_approved", BadgeInviteUiState.badgeReviewState(false, "approved", false))
        assertEquals("none", BadgeInviteUiState.badgeReviewState(false, null, false))
        assertEquals("none", BadgeInviteUiState.badgeReviewState(false, "", false))
    }

    @Test
    fun inviteWording_isMonthlyTop5ReferralRewards() {
        assertEquals("0/5 counted invites to qualify", BadgeInviteUiState.inviteProgressText(0, 5))
        assertEquals("3/5 counted invites to qualify", BadgeInviteUiState.inviteProgressText(3, 5))
        assertEquals("5/5 counted invites — qualified", BadgeInviteUiState.inviteProgressText(5, 5))
        assertEquals("7/5 counted invites — qualified", BadgeInviteUiState.inviteProgressText(7, 5))
        // Server target wins; missing/invalid target falls back to 5.
        assertEquals("2/10 counted invites to qualify", BadgeInviteUiState.inviteProgressText(2, 10))
        assertEquals(5, BadgeInviteUiState.inviteTarget(null))
        assertEquals(5, BadgeInviteUiState.inviteTarget(0))
        assertFalse(BadgeInviteUiState.inviteQualified(4, 5))
        assertTrue(BadgeInviteUiState.inviteQualified(5, 5))
        assertEquals(0.6f, BadgeInviteUiState.inviteProgressFraction(3, 5), 0.001f)
        assertEquals(1f, BadgeInviteUiState.inviteProgressFraction(9, 5), 0.001f)
    }

    @Test
    fun readInfo_coversMonthlyLeaderboardRules() {
        val inviteInfo = BadgeInviteUiState.inviteReadInfo(5).joinToString(" ")
        assertTrue(inviteInfo.contains("monthly referral-rewards leaderboard"))
        assertTrue(inviteInfo.contains("at least 5 counted invites"))
        assertTrue(inviteInfo.contains("KSh 18,000"))
        assertTrue(inviteInfo.contains("KSh 13,000"))
        assertTrue(inviteInfo.contains("KSh 9,000"))
        assertTrue(inviteInfo.contains("whoever reached that total first ranks higher"))
        assertFalse(Regex("""\bdraw\b""", RegexOption.IGNORE_CASE).containsMatchIn(inviteInfo))
        assertFalse(inviteInfo.contains("prize", ignoreCase = true))
        assertTrue(inviteInfo.contains("Top 100"))
        assertTrue(inviteInfo.contains("monetization balance"))
        assertTrue(inviteInfo.contains("no separate Invite & Win withdrawal"))
        assertTrue(inviteInfo.contains("One invite counts per device and per account"))
        assertTrue(inviteInfo.contains("deleting and reinstalling"))
        assertTrue(inviteInfo.contains("hashed device signal"))
        val badgeInfo = BadgeInviteUiState.badgeReadInfo.joinToString(" ")
        assertTrue(badgeInfo.contains("Under review"))
        assertTrue(badgeInfo.contains("charged in Kenyan shillings"))
        assertFalse((inviteInfo + badgeInfo).contains("genuine", ignoreCase = true))
    }

    @Test
    fun benefits_differPerTier() {
        val permanent = BadgeInviteUiState.badgeBenefits("permanent")
        val monthly = BadgeInviteUiState.badgeBenefits("monthly")
        assertTrue(permanent.any { it.contains("Permanent verification badge") })
        assertTrue(permanent.any { it.contains("no recurring renewal") })
        assertTrue(monthly.any { it.contains("while your subscription is active") })
        assertTrue(monthly.any { it.contains("Monthly renewal") })
    }

    @Test
    fun prices_displayInUserCurrencyButChargeKes() {
        val usd = BadgeInviteUiState.DisplayCurrency(
            code = "USD", symbol = "$", minorUnits = 2, ratePerUsd = 1.0, kesPerUsd = 131.0
        )
        assertEquals("$ 3.82", BadgeInviteUiState.formatKesDisplay(500.0, usd))
        assertEquals("Charged in KSh 500 via Paystack", BadgeInviteUiState.chargeNote(500.0))
        // KES display and missing rates fail closed to the exact KSh amount.
        assertEquals("KSh 500", BadgeInviteUiState.formatKesDisplay(500.0, null))
        assertEquals(
            "KSh 200",
            BadgeInviteUiState.formatKesDisplay(
                200.0,
                BadgeInviteUiState.DisplayCurrency("USD", "$", 2, null, 131.0)
            )
        )
        assertEquals(
            "KSh 200",
            BadgeInviteUiState.formatKesDisplay(
                200.0,
                BadgeInviteUiState.DisplayCurrency("KES", "KSh", 2, 131.0, 131.0)
            )
        )
        assertEquals("KSh 50,000", BadgeInviteUiState.formatKes(50_000.0))
    }

    @Test
    fun handleWarning_permanentNeverChanges() {
        val warning = BadgeInviteUiState.handleIdWarning("permanent", "hillarywerunga")
        assertTrue(warning.contains("@hillarywerunga"))
        assertTrue(warning.contains("matches the name on your ID"))
        assertTrue(warning.contains("never changes"))
        assertTrue(warning.contains("account transfer"))
        assertTrue(BadgeInviteUiState.badgeReadInfo.joinToString(" ").contains("never changes"))
        assertTrue(BadgeInviteUiState.badgeBenefits("permanent")
            .any { it.contains("Boost straight into monetization after 30 days") })
    }

    @Test
    fun permanentCountdown_countsDownToEligibility() {
        assertEquals("20 days to monetization",
            BadgeInviteUiState.permanentCountdownTitle(20, false, false))
        assertEquals("1 day to monetization",
            BadgeInviteUiState.permanentCountdownTitle(1, false, false))
        assertEquals("Monetization unlocked",
            BadgeInviteUiState.permanentCountdownTitle(0, true, true))
        val msg = BadgeInviteUiState.permanentCountdownMessage(20, 30, "2027-01-31T00:00:00Z", false, false)
        assertTrue(msg.contains("boosts you straight into monetization"))
        assertTrue(msg.contains("20 days to go"))
        assertTrue(msg.contains("2027-01-31"))
        assertEquals(0.5f, BadgeInviteUiState.permanentCountdownFraction(15, 30), 0.001f)
        assertEquals(1f, BadgeInviteUiState.permanentCountdownFraction(45, 30), 0.001f)
    }
}
