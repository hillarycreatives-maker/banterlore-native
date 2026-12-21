package com.banterlore.app

import com.banterlore.app.chat.ChatConversation
import com.banterlore.app.chat.ChatLocalStore
import com.banterlore.app.chat.ChatPartner
import com.banterlore.app.chat.InboxRow
import com.banterlore.app.chat.SupabaseChatRepository
import com.banterlore.app.recommendations.ContactRecommendationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagingAndAccountLogicTest {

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
}
