package com.banterlore.app.chat

/**
 * Pure group rules shared by the native group screens, search and push
 * handling. Kept Android-free so the rules are unit-testable.
 *
 * Hillary's private-group rule: a private group is never shown in search,
 * discover, or the Private Groups page to a non-member. The Private Groups
 * page lists only private groups the user already belongs to. A non-member
 * can reach a private group only by opening an exact invite link or by
 * searching the exact invite code/link, and then sees the join UI only.
 * Only a group admin may send/share the invite.
 */
object GroupChatUiState {

    const val PRIVATE_LOCKED_MESSAGE =
        "This group is private, please join to see its contents"

    const val PRIVATE_GROUPS_EMPTY_MESSAGE =
        "You haven't joined any private groups. Join one and they will show here."

    /** Discover/search/public lists: public groups only, for everyone. */
    fun isDiscoverable(isPrivate: Boolean): Boolean = !isPrivate

    /**
     * Whether a group may appear in a list (discover, search results,
     * Public/Private/My tabs). Private groups appear only for members;
     * [exactInviteMatch] is the single exception and is only true when the
     * user searched/opened the exact invite code or link for that group.
     */
    fun isVisibleInList(
        isPrivate: Boolean,
        isMember: Boolean,
        exactInviteMatch: Boolean = false
    ): Boolean = !isPrivate || isMember || exactInviteMatch

    /** Sub-tab membership for the Groups page. */
    fun matchesSubTab(tab: GroupSubTab, isPrivate: Boolean, isMember: Boolean): Boolean =
        when (tab) {
            GroupSubTab.PUBLIC -> !isPrivate
            // Private Groups page: member private groups only.
            GroupSubTab.PRIVATE -> isPrivate && isMember
            GroupSubTab.MINE -> isMember
        }

    /** History may be read by members, and by anyone for a public group. */
    fun canReadHistory(isPrivate: Boolean, isMember: Boolean): Boolean =
        !isPrivate || isMember

    /** Only members can post; public non-members get read-only history. */
    fun canSend(isMember: Boolean): Boolean = isMember

    /** Only a group admin (creator included) may send/share an invite. */
    fun canSendInvite(isAdmin: Boolean, isCreator: Boolean): Boolean =
        isAdmin || isCreator

    /** My messages align right; everyone else's align left. */
    fun alignRight(isMine: Boolean): Boolean = isMine

    /** Sender name/avatar are shown for other people's group messages. */
    fun showSenderIdentity(isMine: Boolean, showSenderName: Boolean): Boolean =
        showSenderName && !isMine

    /**
     * Group push is opt-in and OFF by default: a push may be shown only when
     * the account-level toggle AND the per-group toggle are both on, and the
     * group is not currently muted.
     */
    fun shouldShowGroupPush(
        accountPushEnabled: Boolean,
        groupPushEnabled: Boolean,
        mutedUntilMs: Long,
        nowMs: Long,
        alertOnlyOnMentions: Boolean = false,
        isMention: Boolean = false
    ): Boolean {
        if (!accountPushEnabled || !groupPushEnabled) return false
        if (mutedUntilMs > nowMs) return false
        if (alertOnlyOnMentions && !isMention) return false
        return true
    }

    data class GroupRouteTarget(
        val groupId: String? = null,
        val messageId: String? = null,
        val inviteCode: String? = null,
        val openGroupsTab: Boolean = false,
        val groupSubTab: GroupSubTab? = null,
        val openGroupSettings: Boolean = false
    )

    /**
     * Parse every route shape that can point at groups so push taps, deep
     * links and bundled-web navigation all land on the same native screen:
     *  - /messages?tab=groups[&subtab=public|private|mine]
     *  - /messages/groups[/<groupId>[?message=<messageId>]]
     *  - /messages/group/<groupId>
     *  - /messages?group_id=<id>[&message=<messageId>]
     *  - /messages?group_invite=<id-or-code>[&code=<code>]
     *  - /groups/invite/<code> (backend invite_path), legacy /groups/join/<code>,
     *    /s/group/<id>[?code=<code>]
     *  - /messages/settings/groups, /settings/groups (account group settings)
     * Returns null for routes that are not group routes.
     */
    fun parseGroupRoute(route: String?): GroupRouteTarget? {
        val raw = route?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val pathAndQuery = raw.substringBefore('#')
        val path = pathAndQuery.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        val query = parseQuery(pathAndQuery.substringAfter('?', ""))

        fun subTab(): GroupSubTab? = when (query["subtab"]?.lowercase()) {
            "public" -> GroupSubTab.PUBLIC
            "private" -> GroupSubTab.PRIVATE
            "mine", "my", "my-groups" -> GroupSubTab.MINE
            else -> null
        }

        return when {
            path == "/messages/settings/groups" || path == "/settings/groups" ->
                GroupRouteTarget(openGroupSettings = true)

            path == "/messages" && query["tab"]?.equals("groups", true) == true ->
                GroupRouteTarget(openGroupsTab = true, groupSubTab = subTab())

            path == "/messages/groups" || path == "/messages/group" ->
                GroupRouteTarget(openGroupsTab = true, groupSubTab = subTab())

            path.startsWith("/messages/groups/") -> {
                val id = decode(path.removePrefix("/messages/groups/").substringBefore('/'))
                if (id.isBlank()) GroupRouteTarget(openGroupsTab = true)
                else GroupRouteTarget(
                    groupId = id,
                    messageId = query["message"]?.takeIf { it.isNotBlank() }
                        ?: query["message_id"]?.takeIf { it.isNotBlank() },
                    inviteCode = query["code"]?.takeIf { it.isNotBlank() }
                )
            }

            path.startsWith("/messages/group/") -> {
                val id = decode(path.removePrefix("/messages/group/").substringBefore('/'))
                if (id.isBlank()) GroupRouteTarget(openGroupsTab = true)
                else GroupRouteTarget(
                    groupId = id,
                    messageId = query["message"]?.takeIf { it.isNotBlank() }
                        ?: query["message_id"]?.takeIf { it.isNotBlank() },
                    inviteCode = query["code"]?.takeIf { it.isNotBlank() }
                )
            }

            path.startsWith("/groups/invite/") || path.startsWith("/groups/join/") -> {
                val prefix = if (path.startsWith("/groups/invite/")) "/groups/invite/" else "/groups/join/"
                val code = decode(path.removePrefix(prefix).substringBefore('/'))
                if (code.isBlank()) null else GroupRouteTarget(inviteCode = code)
            }

            path.startsWith("/s/group/") -> {
                val id = decode(path.removePrefix("/s/group/").substringBefore('/'))
                if (id.isBlank()) null
                else GroupRouteTarget(
                    groupId = id,
                    inviteCode = query["code"]?.takeIf { it.isNotBlank() }
                )
            }

            path == "/messages" && !query["group_id"].isNullOrBlank() ->
                GroupRouteTarget(
                    groupId = query["group_id"],
                    messageId = query["message"]?.takeIf { it.isNotBlank() }
                        ?: query["message_id"]?.takeIf { it.isNotBlank() },
                    inviteCode = query["code"]?.takeIf { it.isNotBlank() }
                )

            path == "/messages" && !query["group_invite"].isNullOrBlank() -> {
                val invite = query["group_invite"].orEmpty()
                val code = query["code"]?.takeIf { it.isNotBlank() }
                // group_invite historically carries the group id; when a
                // separate code is present the id identifies the group and
                // the code proves the invite. Without a code, treat the
                // value as an invite code to resolve exactly.
                if (code != null) GroupRouteTarget(groupId = invite, inviteCode = code)
                else GroupRouteTarget(inviteCode = invite)
            }

            else -> null
        }
    }

    /**
     * Extract an exact invite code from user input: a full invite link
     * (…/groups/invite/<code>, …?group_invite=<code>, …?code=<code>) or a bare
     * code. Returns null for ordinary search text so private groups stay
     * unfindable by name/description search.
     */
    fun extractInviteCode(input: String?): String? {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty() || raw.contains(' ')) return null

        parseGroupRoute(raw)?.inviteCode?.let { return it }
        // Full URLs: keep only the path+query portion for route parsing.
        val schemeIdx = raw.indexOf("://")
        if (schemeIdx >= 0) {
            val rest = raw.substring(schemeIdx + 3)
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                parseGroupRoute(rest.substring(slash))?.inviteCode?.let { return it }
            }
            return null
        }
        if (raw.contains('/')) {
            parseGroupRoute("/$raw")?.inviteCode?.let { return it }
            return null
        }
        // Bare code: backend invite codes are 64 hex characters (legacy
        // codes were shorter) and always contain a digit, unlike a word.
        val looksLikeCode = raw.length in 8..64 &&
            raw.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
            raw.any { it.isDigit() || it == '-' || it == '_' }
        return if (looksLikeCode) raw else null
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else decode(pair.substring(0, idx)) to decode(pair.substring(idx + 1))
        }.toMap()
    }

    private fun decode(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }
}
