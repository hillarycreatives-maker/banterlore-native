package com.banterlore.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatUiStateTest {

    @Test
    fun privateGroupNeverListsForNonMember() {
        assertFalse(GroupChatUiState.isVisibleInList(isPrivate = true, isMember = false))
        assertTrue(GroupChatUiState.isVisibleInList(isPrivate = true, isMember = true))
        assertTrue(GroupChatUiState.isVisibleInList(isPrivate = false, isMember = false))
        // Exact invite match is the only non-member exception.
        assertTrue(
            GroupChatUiState.isVisibleInList(
                isPrivate = true, isMember = false, exactInviteMatch = true
            )
        )
        assertFalse(GroupChatUiState.isDiscoverable(isPrivate = true))
        assertTrue(GroupChatUiState.isDiscoverable(isPrivate = false))
    }

    @Test
    fun privateGroupsPageIsMemberOnly() {
        assertFalse(
            GroupChatUiState.matchesSubTab(GroupSubTab.PRIVATE, isPrivate = true, isMember = false)
        )
        assertTrue(
            GroupChatUiState.matchesSubTab(GroupSubTab.PRIVATE, isPrivate = true, isMember = true)
        )
        assertFalse(
            GroupChatUiState.matchesSubTab(GroupSubTab.PRIVATE, isPrivate = false, isMember = true)
        )
        assertTrue(
            GroupChatUiState.matchesSubTab(GroupSubTab.PUBLIC, isPrivate = false, isMember = false)
        )
        assertTrue(
            GroupChatUiState.matchesSubTab(GroupSubTab.MINE, isPrivate = true, isMember = true)
        )
        assertEquals(
            "You haven't joined any private groups. Join one and they will show here.",
            GroupChatUiState.PRIVATE_GROUPS_EMPTY_MESSAGE
        )
    }

    @Test
    fun historyAndSendingRules() {
        assertTrue(GroupChatUiState.canReadHistory(isPrivate = false, isMember = false))
        assertFalse(GroupChatUiState.canReadHistory(isPrivate = true, isMember = false))
        assertTrue(GroupChatUiState.canReadHistory(isPrivate = true, isMember = true))
        assertFalse(GroupChatUiState.canSend(isMember = false))
        assertTrue(GroupChatUiState.canSend(isMember = true))
        assertEquals(
            "This group is private, please join to see its contents",
            GroupChatUiState.PRIVATE_LOCKED_MESSAGE
        )
    }

    @Test
    fun onlyAdminSendsInvite() {
        assertTrue(GroupChatUiState.canSendInvite(isAdmin = true, isCreator = false))
        assertTrue(GroupChatUiState.canSendInvite(isAdmin = false, isCreator = true))
        assertFalse(GroupChatUiState.canSendInvite(isAdmin = false, isCreator = false))
    }

    @Test
    fun alignmentAndIdentity() {
        assertTrue(GroupChatUiState.alignRight(isMine = true))
        assertFalse(GroupChatUiState.alignRight(isMine = false))
        assertTrue(GroupChatUiState.showSenderIdentity(isMine = false, showSenderName = true))
        assertFalse(GroupChatUiState.showSenderIdentity(isMine = true, showSenderName = true))
        assertFalse(GroupChatUiState.showSenderIdentity(isMine = false, showSenderName = false))
    }

    @Test
    fun groupPushDefaultsOffAndNeedsBothOptIns() {
        assertFalse(GroupSettings().groupPushEnabled)
        assertFalse(IndividualGroupSettings().pushEnabled)
        val now = 1_000_000L
        assertFalse(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = false, groupPushEnabled = true,
                mutedUntilMs = 0L, nowMs = now
            )
        )
        assertFalse(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = true, groupPushEnabled = false,
                mutedUntilMs = 0L, nowMs = now
            )
        )
        assertTrue(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = true, groupPushEnabled = true,
                mutedUntilMs = 0L, nowMs = now
            )
        )
        assertFalse(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = true, groupPushEnabled = true,
                mutedUntilMs = now + 60_000L, nowMs = now
            )
        )
        assertFalse(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = true, groupPushEnabled = true,
                mutedUntilMs = 0L, nowMs = now,
                alertOnlyOnMentions = true, isMention = false
            )
        )
        assertTrue(
            GroupChatUiState.shouldShowGroupPush(
                accountPushEnabled = true, groupPushEnabled = true,
                mutedUntilMs = 0L, nowMs = now,
                alertOnlyOnMentions = true, isMention = true
            )
        )
    }

    @Test
    fun groupRoutesParse() {
        assertTrue(GroupChatUiState.parseGroupRoute("/messages?tab=groups")!!.openGroupsTab)
        assertEquals(
            GroupSubTab.PRIVATE,
            GroupChatUiState.parseGroupRoute("/messages?tab=groups&subtab=private")!!.groupSubTab
        )
        assertEquals(
            GroupSubTab.MINE,
            GroupChatUiState.parseGroupRoute("/messages/groups?subtab=mine")!!.groupSubTab
        )
        val thread = GroupChatUiState.parseGroupRoute("/messages/groups/abc-123?message=m9")!!
        assertEquals("abc-123", thread.groupId)
        assertEquals("m9", thread.messageId)
        assertEquals(
            "abc-123",
            GroupChatUiState.parseGroupRoute("/messages?group_id=abc-123&message=m9")!!.groupId
        )
        assertEquals(
            "code42x",
            GroupChatUiState.parseGroupRoute("/groups/join/code42x")!!.inviteCode
        )
        val legacy = GroupChatUiState.parseGroupRoute(
            "/messages?group_invite=abc-123&code=code42x"
        )!!
        assertEquals("abc-123", legacy.groupId)
        assertEquals("code42x", legacy.inviteCode)
        assertTrue(GroupChatUiState.parseGroupRoute("/settings/groups")!!.openGroupSettings)
        assertNull(GroupChatUiState.parseGroupRoute("/messages/some-user-id"))
        assertNull(GroupChatUiState.parseGroupRoute("/feed"))
        assertNull(GroupChatUiState.parseGroupRoute(null))
    }

    @Test
    fun inviteCodeExtractionIsExactOnly() {
        assertEquals(
            "code42x",
            GroupChatUiState.extractInviteCode("https://banterlore.app/groups/join/code42x")
        )
        assertEquals(
            "code42x",
            GroupChatUiState.extractInviteCode("/messages?group_invite=code42x")
        )
        assertEquals("abc12345", GroupChatUiState.extractInviteCode("abc12345"))
        // Ordinary words / phrases never resolve a private group.
        assertNull(GroupChatUiState.extractInviteCode("music lovers"))
        assertNull(GroupChatUiState.extractInviteCode("musiclovers"))
        assertNull(GroupChatUiState.extractInviteCode(""))
        assertNull(GroupChatUiState.extractInviteCode(null))
    }
}
