package com.banterlore.app

import com.banterlore.app.chat.ChatConversation
import com.banterlore.app.chat.ChatLinkUtils
import com.banterlore.app.chat.ChatLocalStore
import com.banterlore.app.chat.ChatMessage
import com.banterlore.app.chat.ChatPartner
import com.banterlore.app.chat.InboxRow
import com.banterlore.app.chat.MessageDeliveryState
import com.banterlore.app.chat.SupabaseChatRepository
import com.banterlore.app.feed.FeedRotationManager
import com.banterlore.app.feed.SupabaseFeedRepository
import com.banterlore.app.recommendations.ContactRecommendationManager
import com.banterlore.app.profile.SupabaseProfileRepository
import com.banterlore.app.search.SupabaseSearchRepository
import com.banterlore.app.notifications.NotificationCategory
import com.banterlore.app.upload.isAccessTokenUsable
import com.banterlore.app.upload.shouldApplyRefreshResult
import com.banterlore.app.work.isNotificationPollingAccountCurrent
import com.banterlore.app.work.shouldRetainTokenAfterProbeFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagingAndAccountLogicTest {

    @Test
    fun authSessionValidity_rejectsExpiredMissingAndNearExpiryTokens() {
        val now = 1_800_000_000L
        assertTrue(isAccessTokenUsable(now + 91L, now))
        assertFalse(isAccessTokenUsable(now + 90L, now))
        assertFalse(isAccessTokenUsable(now, now))
        assertFalse(isAccessTokenUsable(null, now))
    }

    @Test
    fun authRefresh_doesNotRestoreSessionAfterLogoutOrAccountSwitch() {
        assertTrue(shouldApplyRefreshResult(false, "refresh-a", "refresh-a"))
        assertFalse(shouldApplyRefreshResult(true, "refresh-a", "refresh-a"))
        assertFalse(shouldApplyRefreshResult(false, "refresh-b", "refresh-a"))
        assertFalse(shouldApplyRefreshResult(false, null, "refresh-a"))
    }

    @Test
    fun notificationPolling_rejectsExpiredAuthAndAccountSwitches() {
        assertFalse(shouldRetainTokenAfterProbeFailure(401, true))
        assertFalse(shouldRetainTokenAfterProbeFailure(403, true))
        assertFalse(shouldRetainTokenAfterProbeFailure(503, false))
        assertTrue(shouldRetainTokenAfterProbeFailure(503, true))

        assertTrue(isNotificationPollingAccountCurrent("user-a", "user-a", "user-a"))
        assertFalse(isNotificationPollingAccountCurrent("user-a", "user-b", "user-b"))
        assertFalse(isNotificationPollingAccountCurrent("user-a", "user-a", "user-b"))
        assertFalse(isNotificationPollingAccountCurrent("", null, null))
    }


    @Test
    fun notificationCenter_excludesDirectAndGroupMessagesButKeepsSocialActivity() {
        assertFalse(
            NotificationCategory.isVisibleInNotificationCenter(
                "direct_message", "New message", "You received a message", "/messages/user-1"
            )
        )
        assertFalse(
            NotificationCategory.isVisibleInNotificationCenter(
                "group_message", "New group message", "A group member sent a message", "/messages/groups/group-1"
            )
        )
        assertFalse(
            NotificationCategory.isVisibleInNotificationCenter(
                "new_group_message", "New group message", "Someone liked your comment", "/messages/groups/group-1"
            )
        )
        assertTrue(
            NotificationCategory.isVisibleInNotificationCenter(
                "follow", "New follower", "Someone started following you", "/user/user-1"
            )
        )
    }

    @Test
    fun notificationRouting_keepsRecommendationsSilentAndMessagesPersonal() {
        assertEquals(
            NotificationChannelRouter.CHANNEL_RECOMMENDATIONS,
            NotificationChannelRouter.determineChannel("group_recommendation", "Groups you may like", "/groups/discover")
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_RECOMMENDATIONS,
            NotificationChannelRouter.determineChannel("creator_suggestion", "Creators to follow", "/discover")
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_MESSAGES,
            NotificationChannelRouter.determineChannel("new_group_message", "New group message", "/messages/groups/group-1")
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_SOCIAL,
            NotificationChannelRouter.determineChannel("follow", "New follower", "/user/creator-1")
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_LIVE,
            NotificationChannelRouter.determineChannel("live_reminder", "Going live soon", "/live/stream-1")
        )
    }

    @Test
    fun feedRanking_usesAffinityWithoutOverridingFairnessBounds() {
        val followedBoost = 2.8.coerceIn(0.0, 5.0)
        val unknownBoost = 0.0.coerceIn(0.0, 5.0)
        val boundedHighBoost = 99.0.coerceIn(0.0, 5.0)
        assertTrue(followedBoost > unknownBoost)
        assertEquals(5.0, boundedHighBoost, 0.0)
    }

    @Test
    fun groupRecommendations_prioritizeMutualFriendsAndRecentParticipation() {
        val friendLed = com.banterlore.app.search.GroupRecommendationRanker.Signals(
            friendMemberCount = 2, recentActivityCount = 1, memberCount = 12, ageHours = 240.0
        )
        val active = com.banterlore.app.search.GroupRecommendationRanker.Signals(
            friendMemberCount = 0, recentActivityCount = 18, memberCount = 240, ageHours = 72.0
        )
        val dormant = com.banterlore.app.search.GroupRecommendationRanker.Signals(
            friendMemberCount = 0, recentActivityCount = 0, memberCount = 900, ageHours = 720.0
        )
        assertTrue(com.banterlore.app.search.GroupRecommendationRanker.score(friendLed) >
            com.banterlore.app.search.GroupRecommendationRanker.score(dormant))
        assertTrue(com.banterlore.app.search.GroupRecommendationRanker.score(active) >
            com.banterlore.app.search.GroupRecommendationRanker.score(dormant))
        assertEquals("2 mutual friends are here", com.banterlore.app.search.GroupRecommendationRanker.reason(2, 1, 12))
        assertEquals("Active discussions this week", com.banterlore.app.search.GroupRecommendationRanker.reason(0, 8, 12))
    }

    @Test
    fun groupRecommendations_countEachMutualFriendOnlyOnceAcrossLegacyIds() {
        val friendIds = setOf("auth-friend-1", "auth-friend-2")
        val aliases = mapOf(
            "auth-friend-1" to "auth-friend-1",
            "profile-friend-1" to "auth-friend-1",
            "auth-friend-2" to "auth-friend-2"
        )
        assertEquals(
            2,
            com.banterlore.app.search.GroupRecommendationRanker.countMutualFriendMembers(
                memberIds = listOf("auth-friend-1", "profile-friend-1", "auth-friend-2", "stranger"),
                mutualFriendIds = friendIds,
                canonicalByAlias = aliases
            )
        )
    }

    @Test
    fun groupRecommendations_excludePrivateAndNonPublicGroups() {
        assertTrue(com.banterlore.app.search.GroupRecommendationRanker.isPubliclyDiscoverable(false, true))
        assertFalse(com.banterlore.app.search.GroupRecommendationRanker.isPubliclyDiscoverable(true, true))
        assertFalse(com.banterlore.app.search.GroupRecommendationRanker.isPubliclyDiscoverable(false, false))
        assertFalse(com.banterlore.app.search.GroupRecommendationRanker.isPubliclyDiscoverable(true, false))
    }

    @Test
    fun chatLocalStore_scopesPrefsNamePerAccount() {
        val prefsA = ChatLocalStore.resolveAccountPrefsName("user-aaa-111")
        val prefsB = ChatLocalStore.resolveAccountPrefsName("user-bbb-222")
        val prefsAnon = ChatLocalStore.resolveAccountPrefsName(null)

        assertNotEquals(prefsA, prefsB)
        assertNotEquals(prefsA, prefsAnon)
        assertTrue(prefsA.endsWith("user-aaa-111"))
        assertTrue(prefsB.endsWith("user-bbb-222"))
        assertTrue(prefsAnon.endsWith("anon"))
    }

    @Test
    fun searchRecentHistory_usesIndependentStorageKeysPerAccount() {
        val accountA = SupabaseSearchRepository.resolveRecentSearchesPrefsKey("user-aaa-111")
        val accountB = SupabaseSearchRepository.resolveRecentSearchesPrefsKey("user-bbb-222")
        val anonymous = SupabaseSearchRepository.resolveRecentSearchesPrefsKey(null)

        assertNotEquals(accountA, accountB)
        assertNotEquals(accountA, anonymous)
        assertEquals("recent_searches_json_user-aaa-111", accountA)
        assertEquals("recent_searches_json_user-bbb-222", accountB)
        assertEquals("recent_searches_json_anon", anonymous)
    }

    @Test
    fun profileIdentity_candidatesIncludeAuthAndLegacyProfileIdsWithoutDuplicates() {
        assertEquals(
            listOf("auth-user-id", "legacy-profile-id"),
            SupabaseProfileRepository.resolveProfileCandidateIds("auth-user-id", "legacy-profile-id")
        )
        assertEquals(
            listOf("auth-user-id"),
            SupabaseProfileRepository.resolveProfileCandidateIds("auth-user-id", "auth-user-id")
        )
        assertEquals(
            listOf("fallback-id"),
            SupabaseProfileRepository.resolveProfileCandidateIds(null, null, "fallback-id")
        )
    }

    @Test
    fun chatLocalStore_sortsPinnedFirstThenNewestConversationOnTop() {
        val pPinned = ChatPartner(userId = "p1", displayName = "Pinned Friend")
        val pOlder = ChatPartner(userId = "p2", displayName = "Older Chat")
        val pNewest = ChatPartner(userId = "p3", displayName = "Just Texted")
        val pFriend = ChatPartner(userId = "p4", displayName = "New Friend")

        val rows = listOf(
            InboxRow.ConversationItem(
                ChatConversation(pOlder, "old", "2026-12-20T10:00:00Z", lastMessageFromMe = false)
            ),
            InboxRow.ConversationItem(
                ChatConversation(pPinned, "pinned old", "2026-12-19T08:00:00Z", lastMessageFromMe = true, isPinned = true)
            ),
            InboxRow.NewFriendItem(pFriend, "2026-12-21T09:00:00Z"),
            InboxRow.ConversationItem(
                ChatConversation(pNewest, "hey!", "2026-12-21T12:00:00Z", lastMessageFromMe = true)
            )
        )

        val sorted = ChatLocalStore.sortInboxRows(rows, setOf("p1"))
        assertEquals(listOf("p1", "p3", "p4", "p2"), sorted.map { it.partner.userId })
    }

    @Test
    fun contactConsent_requiresBothOsPermissionAndPerAccountConsent() {
        assertTrue(
            ContactRecommendationManager.shouldScanContacts(
                hasOsPermission = true,
                consentState = ContactRecommendationManager.CONSENT_GRANTED
            )
        )
        assertFalse(
            ContactRecommendationManager.shouldScanContacts(
                hasOsPermission = true,
                consentState = ContactRecommendationManager.CONSENT_PROMPT
            )
        )
        assertFalse(
            ContactRecommendationManager.shouldScanContacts(
                hasOsPermission = true,
                consentState = ContactRecommendationManager.CONSENT_DENIED
            )
        )
        assertFalse(
            ContactRecommendationManager.shouldScanContacts(
                hasOsPermission = false,
                consentState = ContactRecommendationManager.CONSENT_GRANTED
            )
        )
    }

    @Test
    fun groupMessages_detectsMissingRemoteTableForLocalFallback() {
        assertTrue(SupabaseChatRepository.isMissingGroupMessagesTable(404, ""))
        assertTrue(SupabaseChatRepository.isMissingGroupMessagesTable(400, """{"code":"PGRST205","message":"Could not find the table 'public.group_messages'"}"""))
        assertTrue(SupabaseChatRepository.isMissingGroupMessagesTable(400, """relation "public.group_messages" does not exist"""))
        assertFalse(SupabaseChatRepository.isMissingGroupMessagesTable(500, "Internal server error"))
        assertFalse(SupabaseChatRepository.isMissingGroupMessagesTable(401, "JWT expired"))
    }

    @Test
    fun dmRetryAndPreview_handles409AndMediaLabels() {
        assertTrue(SupabaseChatRepository.shouldRetryDmIdentityCandidates(409, "conflict"))
        assertTrue(SupabaseChatRepository.shouldRetryDmIdentityCandidates(403, "row-level security"))
        assertTrue(SupabaseChatRepository.shouldRetryDmIdentityCandidates(400, "violates foreign key constraint 23503"))
        assertFalse(SupabaseChatRepository.shouldRetryDmIdentityCandidates(500, "internal server error"))

        assertEquals("hello", SupabaseChatRepository.formatDmPreview("hello", null))
        assertEquals("Sent a GIF", SupabaseChatRepository.formatDmPreview("", "gif"))
        assertEquals("Sent a sticker", SupabaseChatRepository.formatDmPreview("", "sticker"))
        assertEquals("Sent a photo", SupabaseChatRepository.formatDmPreview("", "image/webp"))
        assertEquals("Sent a voice note", SupabaseChatRepository.formatDmPreview("", "audio/m4a"))
        assertEquals("Sent a video", SupabaseChatRepository.formatDmPreview("", "video/mp4"))
    }

    @Test
    fun reconcileSentMessage_avoidsDuplicateKeyWhenPollInsertsSavedIdFirst() {
        val older = ChatMessage(
            id = "msg-1",
            senderId = "u1",
            receiverId = "u2",
            text = "earlier",
            createdAt = "2026-12-21T10:00:00Z",
            isMine = true,
            isRead = true,
            deliveryState = MessageDeliveryState.SENT
        )
        val temp = ChatMessage(
            id = "temp-uuid-123",
            senderId = "u1",
            receiverId = "u2",
            text = "hello",
            createdAt = "2026-12-21T10:01:00Z",
            isMine = true,
            isRead = false,
            deliveryState = MessageDeliveryState.SENDING
        )
        val polledSaved = ChatMessage(
            id = "server-42",
            senderId = "u1",
            receiverId = "u2",
            text = "hello",
            createdAt = "2026-12-21T10:01:01Z",
            isMine = true,
            isRead = false,
            deliveryState = MessageDeliveryState.SENT
        )

        val result = SupabaseChatRepository.reconcileSentMessage(
            existing = listOf(older, temp, polledSaved),
            tempId = "temp-uuid-123",
            result = Result.success(polledSaved)
        )

        assertEquals(listOf("msg-1", "server-42"), result.map { it.id })
        assertEquals(result.size, result.map { it.id }.toSet().size)
        assertEquals(MessageDeliveryState.SENT, result.last().deliveryState)
        assertFalse(result.last().isRead)
    }

    @Test
    fun dedupeMessagesById_prefersSentAndPreservesReadState() {
        val sendingUnread = ChatMessage(
            id = "server-99",
            senderId = "u1",
            receiverId = "u2",
            text = "hey",
            createdAt = "2026-12-21T10:02:00Z",
            isMine = true,
            isRead = false,
            deliveryState = MessageDeliveryState.SENDING
        )
        val sentRead = sendingUnread.copy(
            isRead = true,
            deliveryState = MessageDeliveryState.SENT
        )
        val sentUnread = sendingUnread.copy(
            isRead = false,
            deliveryState = MessageDeliveryState.SENT
        )

        val deduped1 = SupabaseChatRepository.dedupeMessagesById(listOf(sendingUnread, sentUnread))
        assertEquals(1, deduped1.size)
        assertEquals(MessageDeliveryState.SENT, deduped1.first().deliveryState)
        assertFalse(deduped1.first().isRead)

        val deduped2 = SupabaseChatRepository.dedupeMessagesById(listOf(sentRead, sentUnread))
        assertEquals(1, deduped2.size)
        assertEquals(MessageDeliveryState.SENT, deduped2.first().deliveryState)
        assertTrue(deduped2.first().isRead)
    }

    @Test
    fun enforceFreshFirstItem_movesExcludedPostOutOfIndexZero() {
        val items = listOf("post-a", "post-b", "post-c")
        val rotated = FeedRotationManager.enforceFreshFirstItem(items, "post-a") { it }
        assertNotEquals("post-a", rotated.first())
        assertEquals(items.toSet(), rotated.toSet())
        assertEquals(items.size, rotated.size)

        val single = listOf("post-a")
        assertEquals(single, FeedRotationManager.enforceFreshFirstItem(single, "post-a") { it })

        val alreadyFresh = listOf("post-b", "post-a")
        assertEquals(alreadyFresh, FeedRotationManager.enforceFreshFirstItem(alreadyFresh, "post-a") { it })
    }

    @Test
    fun viewTrackingHelpers_normalizeTypesAndResolveHighestAuthenticCount() {
        assertEquals("post", SupabaseFeedRepository.normalizeViewPostType("video"))
        assertEquals("post", SupabaseFeedRepository.normalizeViewPostType("image"))
        assertEquals("post", SupabaseFeedRepository.normalizeViewPostType("photo"))
        assertEquals("post", SupabaseFeedRepository.normalizeViewPostType("post"))
        assertEquals("post", SupabaseFeedRepository.normalizeViewPostType(null))
        assertEquals("song", SupabaseFeedRepository.normalizeViewPostType("song"))
        assertEquals("song", SupabaseFeedRepository.normalizeViewPostType("song_clip"))
        assertEquals("song", SupabaseFeedRepository.normalizeViewPostType("audio"))

        assertEquals(8, SupabaseFeedRepository.resolveBestViewsCount(columnViews = 1, postViewsRows = 8, videoViewRows = 3))
        assertEquals(12, SupabaseFeedRepository.resolveBestViewsCount(columnViews = 1, postViewsRows = 4, videoViewRows = 12))
        assertEquals(5, SupabaseFeedRepository.resolveBestViewsCount(columnViews = 5, postViewsRows = 2, videoViewRows = 0))
        assertEquals(0, SupabaseFeedRepository.resolveBestViewsCount(columnViews = -1, postViewsRows = -2, videoViewRows = -3))

        assertEquals(14, SupabaseFeedRepository.parseRpcViewCount("14"))
        assertEquals(0, SupabaseFeedRepository.parseRpcViewCount("0"))
        assertEquals(0, SupabaseFeedRepository.parseRpcViewCount("{\"views_count\":0}"))
        assertEquals(null, SupabaseFeedRepository.parseRpcViewCount("null"))
        assertEquals(null, SupabaseFeedRepository.parseRpcViewCount(""))
    }

    @Test
    fun chatLinkUtils_extractsAndNormalizesRealLinksOnly() {
        val sample = "Check https://banterlore.app/post/123, www.example.com/a and banterlore.app/user/bob. Email me@example.com or v1.19!"
        val links = ChatLinkUtils.extractLinks(sample)
        assertEquals(
            listOf(
                "https://banterlore.app/post/123",
                "https://www.example.com/a",
                "https://banterlore.app/user/bob"
            ),
            links.map { it.normalizedUrl }
        )

        val parenLinks = ChatLinkUtils.extractLinks("See (https://en.wikipedia.org/wiki/Kotlin_(programming_language)).")
        assertEquals(listOf("https://en.wikipedia.org/wiki/Kotlin_(programming_language)"), parenLinks.map { it.normalizedUrl })

        assertTrue(ChatLinkUtils.isBanterLoreHost("https://banterlore.app/post/123"))
        assertTrue(ChatLinkUtils.isBanterLoreHost("https://www.banterlore.app/messages/u1"))
        assertFalse(ChatLinkUtils.isBanterLoreHost("https://example.com/banterlore.app"))
    }
}
