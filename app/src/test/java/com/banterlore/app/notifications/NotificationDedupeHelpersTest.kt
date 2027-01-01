package com.banterlore.app.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationDedupeHelpersTest {

    @Test
    fun followKeyPrefersIdAndNormalisesName() {
        assertEquals("follow:abc", NotificationsSyncHelpers.followActorKey("ABC", "Someone"))
        assertEquals(
            "follow:name:jane doe",
            NotificationsSyncHelpers.followActorKey(null, "  @Jane   Doe ")
        )
        assertNull(NotificationsSyncHelpers.followActorKey(null, "Someone"))
        assertNull(NotificationsSyncHelpers.followActorKey("", ""))
    }

    @Test
    fun oldVerificationGrantIsNotResurfacedAsFresh() {
        val now = 1_800_000_000_000L
        val oldGrant = java.time.Instant.ofEpochMilli(now - 90L * 24 * 3600 * 1000).toString()
        assertNull(
            NotificationsSyncHelpers.syntheticVerificationCreatedAt(oldGrant, 0L, now)
        )
    }

    @Test
    fun verificationTimestampIsStableNeverNow() {
        val now = 1_800_000_000_000L
        val granted = java.time.Instant.ofEpochMilli(now - 3600_000L).toString()
        assertEquals(
            granted,
            NotificationsSyncHelpers.syntheticVerificationCreatedAt(granted, 0L, now)
        )
        val firstSeen = now - 7200_000L
        assertEquals(
            java.time.Instant.ofEpochMilli(firstSeen).toString(),
            NotificationsSyncHelpers.syntheticVerificationCreatedAt("", firstSeen, now)
        )
    }

    @Test
    fun exactDeliveryKeysCoverServerAndRowIds() {
        assertEquals(
            listOf("notif_s1", "notif_r1"),
            NotificationsSyncHelpers.exactDeliveryKeys("s1", "r1")
        )
        assertEquals(
            listOf("notif_s1"),
            NotificationsSyncHelpers.exactDeliveryKeys("s1", "s1")
        )
        assertEquals(emptyList<String>(), NotificationsSyncHelpers.exactDeliveryKeys(null, " "))
    }
}
