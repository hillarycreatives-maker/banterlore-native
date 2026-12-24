package com.banterlore.app

import com.banterlore.app.notifications.NotificationCategory
import com.banterlore.app.notifications.NotificationMuteItem
import com.banterlore.app.notifications.NotificationsSyncHelpers
import com.banterlore.app.upload.Mp4FastStart
import com.banterlore.app.live.LiveSessionGuard
import com.banterlore.app.live.canAdmitTogetherGuest
import com.banterlore.app.live.canPromoteTogetherGuest
import com.banterlore.app.live.reserveTogetherSeat
import com.banterlore.app.live.streamEndRowFilter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AppLogicUnitTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(total)
        System.arraycopy(type.toByteArray(Charsets.US_ASCII), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    @Test
    fun mp4FastStart_movesMoovBeforeMdatAndPreservesMetadata() {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.US_ASCII))
        val mdatPayload = ByteArray(1024) { (it % 251).toByte() }
        val mdat = box("mdat", mdatPayload)

        // Chunk offset initially points inside mdat (after ftyp + 8-byte mdat header)
        val initialChunkOffset = ftyp.size + 8
        val stcoPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version + flags
            putInt(1) // entry_count = 1
            putInt(initialChunkOffset)
        }.array()
        val stco = box("stco", stcoPayload)
        val stbl = box("stbl", stco)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)

        // Arbitrary payload containing "stco" ASCII sequence inside a custom 'free' box inside 'udta'
        // Structural box parsing must NOT corrupt these bytes!
        val decoyBytes = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put("stco".toByteArray(Charsets.US_ASCII))
            putInt(0)
            putInt(1)
            putInt(999)
        }.array()
        val freeInUdta = box("free", decoyBytes)
        val udta = box("udta", freeInUdta)

        val moovStream = ByteArrayOutputStream().apply {
            write(trak)
            write(udta)
        }
        val moov = box("moov", moovStream.toByteArray())

        val inputFile = File.createTempFile("test_in_", ".mp4")
        val outputFile = File.createTempFile("test_out_", ".mp4")
        try {
            inputFile.outputStream().use { fos ->
                fos.write(ftyp)
                fos.write(mdat)
                fos.write(moov)
            }

            val ok = Mp4FastStart.optimize(inputFile, outputFile)
            assertTrue(ok)
            assertEquals(inputFile.length(), outputFile.length())

            val outBytes = outputFile.readBytes()
            val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.BIG_ENDIAN)

            // Verify box order: ftyp -> moov -> mdat
            assertEquals("ftyp", String(outBytes, 4, 4, Charsets.US_ASCII))
            val secondBoxOffset = ftyp.size
            assertEquals("moov", String(outBytes, secondBoxOffset + 4, 4, Charsets.US_ASCII))
            val thirdBoxOffset = ftyp.size + moov.size
            assertEquals("mdat", String(outBytes, thirdBoxOffset + 4, 4, Charsets.US_ASCII))

            // Verify stco chunk offset was shifted by moov.size
            val expectedNewChunkOffset = initialChunkOffset + moov.size
            val stcoOffsetInOut = secondBoxOffset + 8 + 8 + 8 + 8 + 8 // moov+trak+mdia+minf+stbl headers
            assertEquals("stco", String(outBytes, stcoOffsetInOut + 4, 4, Charsets.US_ASCII))
            assertEquals(expectedNewChunkOffset, outBuf.getInt(stcoOffsetInOut + 16))

            // Verify decoy bytes inside udta/free were NOT touched
            val udtaOffsetInOut = secondBoxOffset + 8 + trak.size
            val freePayloadOffset = udtaOffsetInOut + 8 + 8
            val actualDecoy = outBytes.copyOfRange(freePayloadOffset, freePayloadOffset + decoyBytes.size)
            assertArrayEquals(decoyBytes, actualDecoy)
        } finally {
            inputFile.delete()
            outputFile.delete()
        }
    }

    @Test
    fun syntheticNotifications_onlyCreateGenuineRecentOrPostReadEvents() {
        val now = java.time.Instant.parse("2026-12-23T00:00:00Z").toEpochMilli()
        val recent = java.time.Instant.ofEpochMilli(now - 2L * 24L * 60L * 60L * 1000L).toString()
        val old = java.time.Instant.ofEpochMilli(now - 45L * 24L * 60L * 60L * 1000L).toString()
        val beforeSeen = java.time.Instant.ofEpochMilli(now - 10_000L).toString()
        val afterSeen = java.time.Instant.ofEpochMilli(now + 10_000L).toString()

        assertTrue(NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(recent, 0L, now))
        assertFalse(NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(old, 0L, now))
        assertFalse(NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(beforeSeen, now, now))
        assertTrue(NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(afterSeen, now, now))
        assertFalse(NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification("", 0L, now))
        assertFalse(
            NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(
                java.time.Instant.ofEpochMilli(now + 10L * 60L * 1000L).toString(), 0L, now
            )
        )
    }

    @Test
    fun pushNotificationDeduplication_matchesEventIdentityNotJustTitleAndTime() {
        val first = NotificationsSyncHelpers.RawAlertRecord(
            id = "push-1",
            notificationId = "notif-1",
            title = "New Like",
            message = "Alex liked your post",
            actionUrl = "/post/post-1?actor=alex",
            isRead = false,
            createdAt = "2026-12-23T00:00:00Z",
            rawType = "like",
            actorId = "alex",
            postId = "post-1"
        )
        val secondActor = first.copy(
            id = "push-2",
            notificationId = "notif-2",
            message = "Blair liked your post",
            actionUrl = "/post/post-1?actor=blair",
            actorId = "blair"
        )
        assertFalse(NotificationsSyncHelpers.isDuplicatePushEvent(secondActor, listOf(first)))
        assertTrue(NotificationsSyncHelpers.isDuplicatePushEvent(first.copy(id = "db-row"), listOf(first)))
        assertTrue(
            NotificationsSyncHelpers.isDuplicatePushEvent(
                first.copy(id = "push-retry", notificationId = "notif-1"),
                listOf(first)
            )
        )
    }

    @Test
    fun installReferrerHelper_normalizesInviteAndDeepLinkRoutesSafely() {
        val joinRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/join?ref=inviter-uuid-1234"
        )
        assertEquals("/join?ref=inviter-uuid-1234", joinRoute)

        val shortProfileRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/s/profile/creator123"
        )
        assertEquals("/user/creator123", shortProfileRoute)

        val legacyProfileRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/profile/creator123"
        )
        assertEquals("/user/creator123", legacyProfileRoute)
    }

    @Test
    fun liveSessionGuard_rejectsStartupThatCompletesAfterEnd() {
        val guard = LiveSessionGuard()
        val startup = guard.begin()

        assertTrue(guard.isCurrent(startup))
        assertTrue(guard.end())
        assertFalse(guard.isCurrent(startup))
        assertFalse(guard.end())
    }

    @Test
    fun liveSessionGuard_rejectsOldViewerConnectionAfterSwitch() {
        val guard = LiveSessionGuard()
        val firstStream = guard.begin()
        val secondStream = guard.begin()

        assertFalse(guard.isCurrent(firstStream))
        assertTrue(guard.isCurrent(secondStream))
    }

    @Test
    fun togetherAdmission_respectsCapacityAndExistingReservation() {
        assertFalse(canAdmitTogetherGuest(activeGuestCount = 3, pendingInviteCount = 0, guestLimit = 3))
        assertFalse(canAdmitTogetherGuest(activeGuestCount = 2, pendingInviteCount = 1, guestLimit = 3))
        assertTrue(canAdmitTogetherGuest(activeGuestCount = 2, pendingInviteCount = 1, guestLimit = 3, alreadyReserved = true))
        assertFalse(canPromoteTogetherGuest(invitationAccepted = true, mediaPermissionsGranted = false))
        assertFalse(canPromoteTogetherGuest(invitationAccepted = false, mediaPermissionsGranted = true))
        assertTrue(canPromoteTogetherGuest(invitationAccepted = true, mediaPermissionsGranted = true))
    }

    @Test
    fun togetherAdmission_concurrentReservationsNeverExceedCapacity() {
        val capacity = 4
        val reservations = AtomicReference<Set<String>>(emptySet())
        val accepted = AtomicInteger(0)
        val ready = CountDownLatch(12)
        val start = CountDownLatch(1)
        val done = CountDownLatch(12)

        repeat(12) { index ->
            Thread {
                ready.countDown()
                start.await()
                try {
                    val userId = "guest-$index"
                    while (true) {
                        val current = reservations.get()
                        val next = reserveTogetherSeat(
                            activeGuestIds = emptySet(),
                            pendingInviteUserIds = current,
                            guestLimit = capacity,
                            userId = userId
                        ) ?: break
                        if (reservations.compareAndSet(current, next)) {
                            accepted.incrementAndGet()
                            break
                        }
                    }
                } finally {
                    done.countDown()
                }
            }.start()
        }

        assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS))
        start.countDown()
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(capacity, accepted.get())
        assertEquals(capacity, reservations.get().size)
    }

    @Test
    fun streamEndFilter_targetsOnlyTheRequestedStreamRow() {
        assertEquals("id=eq.stream-123", streamEndRowFilter("stream-123"))
    }

    @Test
    fun notificationPollingStopsWhenActiveAccountChanges() {
        assertTrue(com.banterlore.app.work.isNotificationPollingAccountCurrent("user-1", "user-1", "user-1"))
        assertFalse(com.banterlore.app.work.isNotificationPollingAccountCurrent("user-1", "user-2", "user-2"))
        assertFalse(com.banterlore.app.work.isNotificationPollingAccountCurrent("user-1", "user-1", "user-2"))
        assertFalse(com.banterlore.app.work.isNotificationPollingAccountCurrent("user-1", null, "user-1"))
        assertFalse(com.banterlore.app.work.isNotificationPollingAccountCurrent("", "user-1", "user-1"))
    }

    @Test
    fun notificationsReadFilter_requiresRecipientScopeAndDeduplicatesIds() {
        assertEquals(
            "user_id=in.(user-1,user-2)&id=in.(notif-1,notif-2)",
            NotificationsSyncHelpers.buildReadUpdateFilter(
                listOf("user-1", "user-1", "user-2"),
                listOf("notif-1", "notif-1", "notif-2")
            )
        )
        assertEquals(null, NotificationsSyncHelpers.buildReadUpdateFilter(emptyList(), listOf("notif-1")))
        assertEquals(null, NotificationsSyncHelpers.buildReadUpdateFilter(listOf("user-1"), emptyList()))
    }

    @Test
    fun profileCandidateIds_preservesUserProfileAliasesWithoutDuplicates() {
        assertEquals(
            listOf("auth-1", "profile-1", "fallback-1"),
            com.banterlore.app.profile.SupabaseProfileRepository.resolveProfileCandidateIds(
                " auth-1 ", "profile-1", "fallback-1"
            )
        )
    }

    @Test
    fun notificationMuteRulesCoverDirectAndGroupMessageEvents() {
        val mute = listOf(NotificationMuteItem(muteType = "category", targetId = "message", reason = "Messages"))
        listOf("direct_message", "group_message").forEach { eventType ->
            val category = NotificationCategory.fromMeta(eventType, "New message", "You received a message", "/messages")
            assertEquals(NotificationCategory.MESSAGE, category)
            assertTrue(NotificationsSyncHelpers.isMutedByRules(category, null, null, emptyList(), mute))
        }
    }

    @Test
    fun notificationMuteRulesCoverCommentFriendLiveAndTrendingFallbacks() {
        val mutes = listOf(
            NotificationMuteItem(muteType = "category", targetId = "comment", reason = "Comments"),
            NotificationMuteItem(muteType = "category", targetId = "friend", reason = "Friend activity"),
            NotificationMuteItem(muteType = "category", targetId = "live", reason = "Live"),
            NotificationMuteItem(muteType = "category", targetId = "trend", reason = "Trending"),
            NotificationMuteItem(muteType = "post", targetId = "post-1", reason = "Post"),
            NotificationMuteItem(muteType = "comment", targetId = "comment-1", reason = "Comment"),
            NotificationMuteItem(muteType = "user", targetId = "actor-1", reason = "Creator")
        )
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.COMMENT, "post-1", "comment-1", listOf("actor-1"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.FRIEND, "post-2", null, listOf("actor-1"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.LIVE, null, null, listOf("actor-1"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.TREND, "post-2", null, emptyList(), mutes))
    }

    @Test
    fun notificationsSyncHelpers_songContentClassificationHandlesNullableIds() {
        val songs = setOf("song-1", "song-2")
        assertTrue(NotificationsSyncHelpers.isSongContent("song", null, songs))
        assertTrue(NotificationsSyncHelpers.isSongContent(null, "song-1", songs))
        assertTrue(NotificationsSyncHelpers.isSongContent("SONG", "", songs))
        assertFalse(NotificationsSyncHelpers.isSongContent(null, null, songs))
        assertFalse(NotificationsSyncHelpers.isSongContent("post", null, songs))
        assertFalse(NotificationsSyncHelpers.isSongContent("post", "post-1", songs))
    }

    @Test
    fun notificationsSyncHelpers_parsesGroupedActorsAndFiltersPlaceholders() {
        val single = NotificationsSyncHelpers.parseGroupedMessageActors("Alice liked your post")
        assertEquals(listOf("Alice"), single.names)
        assertEquals(1, single.totalCount)

        val multi = NotificationsSyncHelpers.parseGroupedMessageActors(
            "Hi Creator, Alice, Bob, Charlie and 4 others reposted your song"
        )
        assertEquals(listOf("Alice", "Bob", "Charlie"), multi.names)
        assertEquals(7, multi.totalCount)

        val filtered = NotificationsSyncHelpers.parseGroupedMessageActors("User and Someone liked your post")
        assertTrue(filtered.names.isEmpty())
        assertEquals(0, filtered.totalCount)
        assertTrue(NotificationsSyncHelpers.isBadPlaceholderName("User"))
        assertTrue(NotificationsSyncHelpers.isBadPlaceholderName("Loading..."))
        assertFalse(NotificationsSyncHelpers.isBadPlaceholderName("Maya"))
    }

    @Test
    fun notificationsSyncHelpers_formatsHeadersAndVerifiedBadgeRule() {
        val p1 = NotificationsSyncHelpers.MiniProfile("u1", "p1", "Maya", "maya", null, true)
        val p2 = NotificationsSyncHelpers.MiniProfile("u2", "p2", "Leo", "leo", null, false)
        val p3 = NotificationsSyncHelpers.MiniProfile("u3", "p3", "Zara", "zara", null, false)
        val profiles = mapOf("u1" to p1, "u2" to p2, "u3" to p3)
        val verified = setOf("u1")

        val single = NotificationsSyncHelpers.formatGroupedHeader(
            category = NotificationCategory.LIKE,
            rawTitle = "",
            rawMsg = "Maya liked your post",
            actionUrl = null,
            rawType = "like",
            actorIds = listOf("u1"),
            actorNames = listOf("Maya"),
            totalCount = 1,
            targetType = "song",
            profilesMap = profiles,
            verifiedIds = verified,
            liveStatusMap = emptyMap(),
            rawAvatarUrl = null
        )
        assertEquals("Maya", single.displayName)
        assertEquals(" liked your song.", single.suffix)
        assertTrue(single.isVerified)

        val grouped = NotificationsSyncHelpers.formatGroupedHeader(
            category = NotificationCategory.SHARE,
            rawTitle = "",
            rawMsg = "",
            actionUrl = null,
            rawType = "repost",
            actorIds = listOf("u1", "u2", "u3"),
            actorNames = listOf("Maya", "Leo", "Zara"),
            totalCount = 5,
            targetType = "post",
            profilesMap = profiles,
            verifiedIds = verified,
            liveStatusMap = emptyMap(),
            rawAvatarUrl = null
        )
        assertEquals("Maya, Leo, Zara", grouped.displayName)
        assertEquals(" and 2 others reposted your post.", grouped.suffix)
        assertFalse(grouped.isVerified)
    }

    @Test
    fun notificationsSyncHelpers_muteRulesAndFiltersMatchPreNativeLogic() {
        val mutes = listOf(
            NotificationMuteItem(muteType = "category", targetId = "repost", reason = "Reposts"),
            NotificationMuteItem(muteType = "category", targetId = "friend_post", reason = "Friend Activity"),
            NotificationMuteItem(muteType = "category", targetId = "message", reason = "Messages"),
            NotificationMuteItem(muteType = "user", targetId = "u9", reason = "Blocked user"),
            NotificationMuteItem(muteType = "post", targetId = "post-abc", reason = "Post")
        )
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.SHARE, null, null, listOf("u1"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.FRIEND, null, null, listOf("u1"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.MESSAGE, null, null, emptyList(), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.MESSAGE, null, null, listOf("u9"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.LIKE, null, null, listOf("u9"), mutes))
        assertFalse(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.LIKE, null, null, listOf("u9", "u2"), mutes))
        assertTrue(NotificationsSyncHelpers.isMutedByRules(NotificationCategory.COMMENT, "post-abc", null, listOf("u1"), mutes))

        assertTrue(NotificationsSyncHelpers.isRemovedLaughNotif("Time for a laugh", "Enjoy", null))
        assertTrue(NotificationsSyncHelpers.isRemovedLaughNotif("Hi", "Body", "inspiration"))
        assertTrue(NotificationsSyncHelpers.isRecoveryPhoneNotif("Add Recovery Phone", null))
        assertTrue(
            NotificationsSyncHelpers.isOfficialBanterLore(
                "Verification Badge Approved",
                "#verification-badge-details",
                NotificationCategory.SYSTEM,
                "system"
            )
        )
        assertEquals(
            "Love this track!",
            NotificationsSyncHelpers.extractQuotedComment("Maya commented on your song: \"Love this track!\"")
        )
    }

    @Test
    fun groupRecommendation_mutualFriendCountCanonicalizesBothSidesAndDeduplicatesAliases() {
        val aliases = mapOf(
            "profile-friend-1" to "auth-friend-1",
            "profile-friend-2" to "auth-friend-2"
        )

        val count = com.banterlore.app.search.GroupRecommendationRanker.countMutualFriendMembers(
            memberIds = listOf("profile-friend-1", "auth-friend-1", "profile-friend-2", "other-member"),
            mutualFriendIds = setOf("profile-friend-1", "auth-friend-2", "auth-friend-2"),
            canonicalByAlias = aliases
        )

        assertEquals(2, count)
    }

    @Test
    fun groupRecommendation_publicDiscoveryRequiresExplicitPublicAndNotPrivate() {
        val ranker = com.banterlore.app.search.GroupRecommendationRanker
        assertTrue(ranker.isPubliclyDiscoverable(isPrivate = false, isPublic = true))
        assertFalse(ranker.isPubliclyDiscoverable(isPrivate = true, isPublic = true))
        assertFalse(ranker.isPubliclyDiscoverable(isPrivate = false, isPublic = false))
    }

    @Test
    fun groupRecommendation_mutualFriendsOutweighDormantLargeGroupsAndExplainCorrectly() {
        val ranker = com.banterlore.app.search.GroupRecommendationRanker
        val friendDriven = ranker.score(
            com.banterlore.app.search.GroupRecommendationRanker.Signals(friendMemberCount = 2, recentActivityCount = 0, memberCount = 500, ageHours = 720.0)
        )
        val dormantLarge = ranker.score(
            com.banterlore.app.search.GroupRecommendationRanker.Signals(friendMemberCount = 0, recentActivityCount = 0, memberCount = 500, ageHours = 720.0)
        )
        assertTrue(friendDriven > dormantLarge)
        assertEquals("2 people you follow are here", ranker.reason(2, 0, 500))
        assertEquals("Active discussions this week", ranker.reason(0, 5, 500))
    }

    @Test
    fun groupRecommendation_aliasCanonicalizationIgnoresBlankAndWhitespaceIds() {
        val count = com.banterlore.app.search.GroupRecommendationRanker.countMutualFriendMembers(
            memberIds = listOf("", " ", " profile-1 ", "auth-1", "auth-1"),
            mutualFriendIds = setOf("profile-1", "auth-1", "auth-2"),
            canonicalByAlias = mapOf("profile-1" to "auth-1")
        )
        assertEquals(1, count)
    }

}
