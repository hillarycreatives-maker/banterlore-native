package com.banterlore.app

import com.banterlore.app.utils.VerificationBadgeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Held-badge state shared by the creator dashboard and the verification
 * purchase screen: legacy and admin-granted holders count exactly like
 * purchased monthly/permanent holders, and removal/expiry makes buying
 * available again.
 */
class VerificationBadgeStateTest {

    private val now = 1_800_000_000_000L
    private val future = now + 30L * 24L * 60L * 60L * 1000L
    private val past = now - 1_000L

    @Test
    fun legacyHolderWithoutExpiry_isActive() {
        // The 11 legacy rows: entitlement 'legacy', status 'active', no expiry.
        assertTrue(VerificationBadgeState.isActive("active", null, now))
        assertEquals("You have a verification badge.", VerificationBadgeState.alreadyHaveMessage("legacy"))
        assertEquals("Verification badge", VerificationBadgeState.heldBadgeLabel("legacy"))
    }

    @Test
    fun manuallyGrantedHolder_isActive() {
        // Admin grants default to entitlement 'legacy' with no expiry; an
        // admin-granted monthly badge carries a future expiry instead.
        assertTrue(VerificationBadgeState.isActive("active", null, now))
        assertTrue(VerificationBadgeState.isActive("active", future, now))
        assertEquals("You have a verification badge.", VerificationBadgeState.alreadyHaveMessage(""))
        assertEquals("You have a verification badge.", VerificationBadgeState.alreadyHaveMessage(null))
    }

    @Test
    fun purchasedMonthlyAndPermanent_areActive() {
        assertTrue(VerificationBadgeState.isActive("active", future, now))
        assertTrue(VerificationBadgeState.isActive("active", null, now))
        assertEquals("You have a monthly verification badge.", VerificationBadgeState.alreadyHaveMessage("monthly"))
        assertEquals("You have a permanent verification badge.", VerificationBadgeState.alreadyHaveMessage("permanent"))
        assertEquals("Monthly verification", VerificationBadgeState.heldBadgeLabel("monthly"))
        assertEquals("Permanent verification", VerificationBadgeState.heldBadgeLabel("permanent"))
    }

    @Test
    fun removedBadge_isNotActive() {
        // Removal keeps the row with status 'revoked', even for a permanent
        // badge or a monthly badge whose paid period has not ended.
        assertFalse(VerificationBadgeState.isActive("revoked", null, now))
        assertFalse(VerificationBadgeState.isActive("revoked", future, now))
    }

    @Test
    fun expiredMonthlyBadge_isNotActive() {
        assertFalse(VerificationBadgeState.isActive("expired", past, now))
        // Expiry alone also decides before the expiry job flips the status.
        assertFalse(VerificationBadgeState.isActive("active", past, now))
        assertFalse(VerificationBadgeState.isActive("active", now, now))
    }

    @Test
    fun preStatusColumnRows_decideByExpiryAlone() {
        // Fallback query on older backends returns no status column.
        assertTrue(VerificationBadgeState.isActive(null, null, now))
        assertTrue(VerificationBadgeState.isActive("", future, now))
        assertFalse(VerificationBadgeState.isActive(null, past, now))
    }

    @Test
    fun parseExpiresAtMs_acceptsZAndOffsetForms() {
        assertEquals(
            VerificationBadgeState.parseExpiresAtMs("2027-02-01T00:00:00Z"),
            VerificationBadgeState.parseExpiresAtMs("2027-02-01T00:00:00+00:00")
        )
        assertNull(VerificationBadgeState.parseExpiresAtMs(null))
        assertNull(VerificationBadgeState.parseExpiresAtMs(""))
        assertNull(VerificationBadgeState.parseExpiresAtMs("null"))
    }
}
