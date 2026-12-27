package com.banterlore.app.upload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupabaseClientSessionGuardTest {

    @Test
    fun refreshResult_isAcceptedOnlyForTheOriginalActiveAccount() {
        assertTrue(
            shouldApplyRefreshResult(
                explicitLogout = false,
                currentRefreshToken = "refresh-a",
                attemptedRefreshToken = "refresh-a",
                currentUserId = "user-a",
                attemptedUserId = "user-a",
                returnedUserId = "user-a"
            )
        )
        assertFalse(
            shouldApplyRefreshResult(
                explicitLogout = false,
                currentRefreshToken = "refresh-a",
                attemptedRefreshToken = "refresh-a",
                currentUserId = "user-b",
                attemptedUserId = "user-a",
                returnedUserId = "user-a"
            )
        )
        assertFalse(
            shouldApplyRefreshResult(
                explicitLogout = false,
                currentRefreshToken = "refresh-a",
                attemptedRefreshToken = "refresh-a",
                currentUserId = "user-a",
                attemptedUserId = "user-a",
                returnedUserId = "user-b"
            )
        )
    }

    @Test
    fun refreshResult_isRejectedAfterLogoutOrRefreshTokenRotation() {
        assertFalse(
            shouldApplyRefreshResult(
                explicitLogout = true,
                currentRefreshToken = "refresh-a",
                attemptedRefreshToken = "refresh-a",
                currentUserId = "user-a",
                attemptedUserId = "user-a",
                returnedUserId = "user-a"
            )
        )
        assertFalse(
            shouldApplyRefreshResult(
                explicitLogout = false,
                currentRefreshToken = "refresh-b",
                attemptedRefreshToken = "refresh-a",
                currentUserId = "user-a",
                attemptedUserId = "user-a",
                returnedUserId = "user-a"
            )
        )
    }
}
