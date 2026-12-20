package com.banterlore.app.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Instant SharedPreferences-backed persistence for pinned chats, pinned messages,
 * starred messages, favorite GIFs/stickers, viewed stories, and Messaging/Story/Group settings.
 */
class ChatLocalStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // region Pinned Chats
    fun getPinnedChatIds(): Set<String> = prefs.getStringSet(KEY_PINNED_CHATS, emptySet())?.toSet().orEmpty()

    fun togglePinnedChat(partnerId: String): Boolean {
        val current = getPinnedChatIds().toMutableSet()
        val nowPinned = if (current.contains(partnerId)) {
            current.remove(partnerId); false
        } else {
            current.add(partnerId); true
        }
        prefs.edit().putStringSet(KEY_PINNED_CHATS, current).apply()
        return nowPinned
    }
    // endregion

    // region Pinned Messages per Thread
    fun getPinnedMessageId(threadId: String): String? =
        prefs.getString("$KEY_PINNED_MSG_PREFIX$threadId", null)?.takeIf { it.isNotBlank() }

    fun setPinnedMessageId(threadId: String, messageId: String?) {
        val editor = prefs.edit()
        if (messageId.isNullOrBlank()) {
            editor.remove("$KEY_PINNED_MSG_PREFIX$threadId")
        } else {
            editor.putString("$KEY_PINNED_MSG_PREFIX$threadId", messageId)
        }
        editor.apply()
    }
    // endregion

    // region Starred Messages
    fun getStarredMessages(): List<StarredMessageRecord> {
        val raw = prefs.getString(KEY_STARRED_MSGS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val mid = o.optString("messageId", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                StarredMessageRecord(
                    messageId = mid,
                    threadId = o.optString("threadId", ""),
                    threadTitle = o.optString("threadTitle", "Chat"),
                    isGroup = o.optBoolean("isGroup", false),
                    senderName = o.optString("senderName", ""),
                    text = o.optString("text", ""),
                    mediaUrl = o.optString("mediaUrl", "").ifBlank { null },
                    mediaType = o.optString("mediaType", "").ifBlank { null },
                    createdAt = o.optString("createdAt", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getStarredMessageIds(): Set<String> = getStarredMessages().map { it.messageId }.toSet()

    fun toggleStarredMessage(record: StarredMessageRecord): Boolean {
        val current = getStarredMessages().toMutableList()
        val existingIdx = current.indexOfFirst { it.messageId == record.messageId }
        val nowStarred = if (existingIdx >= 0) {
            current.removeAt(existingIdx); false
        } else {
            current.add(0, record); true
        }
        saveStarredMessages(current.take(200))
        return nowStarred
    }

    private fun saveStarredMessages(list: List<StarredMessageRecord>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("messageId", r.messageId)
                    put("threadId", r.threadId)
                    put("threadTitle", r.threadTitle)
                    put("isGroup", r.isGroup)
                    put("senderName", r.senderName)
                    put("text", r.text)
                    put("mediaUrl", r.mediaUrl.orEmpty())
                    put("mediaType", r.mediaType.orEmpty())
                    put("createdAt", r.createdAt)
                }
            )
        }
        prefs.edit().putString(KEY_STARRED_MSGS, arr.toString()).apply()
    }
    // endregion

    // region Local Message Reactions Cache (optimistic + fallback if DB rejects emoji type)
    fun getLocalReactions(messageId: String): Set<String> =
        prefs.getStringSet("$KEY_LOCAL_REACT_PREFIX$messageId", emptySet())?.toSet().orEmpty()

    fun toggleLocalReaction(messageId: String, emoji: String): Boolean {
        val cur = getLocalReactions(messageId).toMutableSet()
        val added = if (cur.contains(emoji)) {
            cur.remove(emoji); false
        } else {
            cur.add(emoji); true
        }
        prefs.edit().putStringSet("$KEY_LOCAL_REACT_PREFIX$messageId", cur).apply()
        return added
    }
    // endregion

    // region Favorite Stickers / GIFs
    fun getFavoriteMediaIds(): Set<String> = prefs.getStringSet(KEY_FAV_MEDIA, emptySet())?.toSet().orEmpty()

    fun toggleFavoriteMedia(id: String): Boolean {
        val cur = getFavoriteMediaIds().toMutableSet()
        val fav = if (cur.contains(id)) {
            cur.remove(id); false
        } else {
            cur.add(id); true
        }
        prefs.edit().putStringSet(KEY_FAV_MEDIA, cur).apply()
        return fav
    }
    // endregion

    // region Viewed Stories
    fun getViewedStoryIds(): Set<String> = prefs.getStringSet(KEY_VIEWED_STORIES, emptySet())?.toSet().orEmpty()

    fun markStoryViewed(storyId: String) {
        val cur = getViewedStoryIds().toMutableSet()
        if (cur.add(storyId)) {
            prefs.edit().putStringSet(KEY_VIEWED_STORIES, cur).apply()
        }
    }
    // endregion

    // region Muted Chats
    fun getMutedChatIds(): Set<String> = prefs.getStringSet(KEY_MUTED_CHATS, emptySet())?.toSet().orEmpty()

    fun toggleMutedChat(partnerId: String): Boolean {
        val cur = getMutedChatIds().toMutableSet()
        val muted = if (cur.contains(partnerId)) {
            cur.remove(partnerId); false
        } else {
            cur.add(partnerId); true
        }
        prefs.edit().putStringSet(KEY_MUTED_CHATS, cur).apply()
        return muted
    }
    // endregion

    // region Settings
    fun getMessagingSettings(): MessagingSettings = MessagingSettings(
        whoCanMessage = prefs.getString("msg_who_can_message", "Everyone") ?: "Everyone",
        whoCanCall = prefs.getString("msg_who_can_call", "Friends") ?: "Friends",
        filterRequests = prefs.getBoolean("msg_filter_requests", true),
        readReceipts = prefs.getBoolean("msg_read_receipts", true),
        typingIndicators = prefs.getBoolean("msg_typing_indicators", true),
        alertSounds = prefs.getBoolean("msg_alert_sounds", true)
    )

    fun saveMessagingSettings(s: MessagingSettings) {
        prefs.edit()
            .putString("msg_who_can_message", s.whoCanMessage)
            .putString("msg_who_can_call", s.whoCanCall)
            .putBoolean("msg_filter_requests", s.filterRequests)
            .putBoolean("msg_read_receipts", s.readReceipts)
            .putBoolean("msg_typing_indicators", s.typingIndicators)
            .putBoolean("msg_alert_sounds", s.alertSounds)
            .apply()
    }

    fun getStorySettings(): StorySettings = StorySettings(
        audience = prefs.getString("story_audience", "Friends") ?: "Friends",
        hiddenUserIds = prefs.getStringSet("story_hidden_ids", emptySet())?.toSet().orEmpty(),
        allowReplies = prefs.getBoolean("story_allow_replies", true),
        allowLinkSharing = prefs.getBoolean("story_allow_link_sharing", true),
        showViewCounts = prefs.getBoolean("story_show_views", true),
        saveToArchive = prefs.getBoolean("story_save_archive", true)
    )

    fun saveStorySettings(s: StorySettings) {
        prefs.edit()
            .putString("story_audience", s.audience)
            .putStringSet("story_hidden_ids", s.hiddenUserIds)
            .putBoolean("story_allow_replies", s.allowReplies)
            .putBoolean("story_allow_link_sharing", s.allowLinkSharing)
            .putBoolean("story_show_views", s.showViewCounts)
            .putBoolean("story_save_archive", s.saveToArchive)
            .apply()
    }

    fun getGroupSettings(): GroupSettings = GroupSettings(
        whoCanAdd = prefs.getString("grp_who_can_add", "Friends") ?: "Friends",
        alertFrequency = prefs.getString("grp_alert_freq", "All") ?: "All",
        highPriorityAlerts = prefs.getBoolean("grp_high_priority", true),
        whoCanTag = prefs.getString("grp_who_can_tag", "Everyone") ?: "Everyone",
        readReceiptsInGroups = prefs.getBoolean("grp_read_receipts", true),
        typingIndicators = prefs.getBoolean("grp_typing_indicators", true),
        disappearingDefault = prefs.getString("grp_disappearing", "Off") ?: "Off",
        autoCleanMedia = prefs.getBoolean("grp_auto_clean", true),
        lowDataUsage = prefs.getBoolean("grp_low_data", false)
    )

    fun saveGroupSettings(s: GroupSettings) {
        prefs.edit()
            .putString("grp_who_can_add", s.whoCanAdd)
            .putString("grp_alert_freq", s.alertFrequency)
            .putBoolean("grp_high_priority", s.highPriorityAlerts)
            .putString("grp_who_can_tag", s.whoCanTag)
            .putBoolean("grp_read_receipts", s.readReceiptsInGroups)
            .putBoolean("grp_typing_indicators", s.typingIndicators)
            .putString("grp_disappearing", s.disappearingDefault)
            .putBoolean("grp_auto_clean", s.autoCleanMedia)
            .putBoolean("grp_low_data", s.lowDataUsage)
            .apply()
    }
    // endregion

    companion object {
        private const val PREFS_NAME = "banterlore_native_chat_store"
        private const val KEY_PINNED_CHATS = "pinned_chat_ids"
        private const val KEY_PINNED_MSG_PREFIX = "pinned_msg_"
        private const val KEY_STARRED_MSGS = "starred_messages_json"
        private const val KEY_LOCAL_REACT_PREFIX = "local_react_"
        private const val KEY_FAV_MEDIA = "favorite_media_ids"
        private const val KEY_VIEWED_STORIES = "viewed_story_ids"
        private const val KEY_MUTED_CHATS = "muted_chat_ids"
    }
}
