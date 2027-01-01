package com.banterlore.app

import com.banterlore.app.announcement.AnnouncementPopup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnouncementPopupTest {

    @Test
    fun versionedKey_neverChangesForThisAnnouncement() {
        assertEquals("badge_invite_2027_01_v1", AnnouncementPopup.ANNOUNCEMENT_KEY)
    }

    @Test
    fun excludedRoutes_authOnboardingPayment() {
        for (path in listOf("/auth", "/onboarding", "/buy-coins", "/wallet/callback", "/badge")) {
            assertTrue(path, AnnouncementPopup.isExcludedPath(path, null))
        }
        assertTrue(AnnouncementPopup.isExcludedPath("/profile", "badge_payment=1"))
        assertFalse(AnnouncementPopup.isExcludedPath("/", null))
        assertFalse(AnnouncementPopup.isExcludedPath("/dashboard", null))
    }

    @Test
    fun prizeText_kesAndFailClosedFallback() {
        assertEquals("KSh 50,000", AnnouncementPopup.prizeText("KES", null, false))
        assertEquals("KSh 50,000", AnnouncementPopup.prizeText("USD", null, false))
        assertEquals("KSh 50,000", AnnouncementPopup.prizeText("USD", -1.0, true))
        assertEquals("KSh 50,000", AnnouncementPopup.prizeText(null, null, false))
    }

    @Test
    fun prizeText_convertedKeepsKshEquivalent() {
        val text = AnnouncementPopup.prizeText("USD", 381.68, true)
        assertTrue(text, text.contains("382"))
        assertTrue(text, text.endsWith("(KSh 50,000)"))
        assertTrue(AnnouncementPopup.body(text).contains("monthly or permanent verification badge"))
        assertTrue(AnnouncementPopup.body(text).contains("creator dashboard"))
    }
}
