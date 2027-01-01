package com.banterlore.app.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.banterlore.app.MainActivity
import com.banterlore.app.NotificationHelper
import com.banterlore.app.WebRouteActivity
import com.banterlore.app.profile.NativeProfileActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper

class NativeChatActivity : ComponentActivity() {

    private var activePartnerId: String? = null

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repository = SupabaseChatRepository(this)
        val initialPartnerId = intent.getStringExtra(EXTRA_PARTNER_ID)?.takeIf { it.isNotBlank() }
        val initialPartnerName = intent.getStringExtra(EXTRA_PARTNER_NAME)?.takeIf { it.isNotBlank() } ?: ""
        val initialPartnerAvatar = intent.getStringExtra(EXTRA_PARTNER_AVATAR)?.takeIf { it.isNotBlank() }
        val initialGroupId = intent.getStringExtra(EXTRA_GROUP_ID)?.takeIf { it.isNotBlank() }
        val initialGroupName = intent.getStringExtra(EXTRA_GROUP_NAME)?.takeIf { it.isNotBlank() } ?: "Community Group"
        val initialGroupAvatar = intent.getStringExtra(EXTRA_GROUP_AVATAR)?.takeIf { it.isNotBlank() }
        val initialGroupDesc = intent.getStringExtra(EXTRA_GROUP_DESC)?.takeIf { it.isNotBlank() } ?: ""
        val initialGroupIsMember = intent.getBooleanExtra(EXTRA_GROUP_IS_MEMBER, false)
        val initialGroupIsPrivate = intent.getBooleanExtra(EXTRA_GROUP_IS_PRIVATE, false)
        val initialGroupPending = intent.getBooleanExtra(EXTRA_GROUP_PENDING_REQUEST, false)
        val initialGroupMemberCount = intent.getIntExtra(EXTRA_GROUP_MEMBER_COUNT, 1).coerceAtLeast(1)
        val initialFocusMessageId = intent.getStringExtra(EXTRA_FOCUS_MESSAGE_ID)?.takeIf { it.isNotBlank() }
        val initialInviteCode = intent.getStringExtra(EXTRA_GROUP_INVITE_CODE)?.takeIf { it.isNotBlank() }
        val openGroupSettings = intent.getBooleanExtra(EXTRA_OPEN_GROUP_SETTINGS, false)
        val startedWithThread = initialPartnerId != null
        val startedWithGroup = initialGroupId != null || initialInviteCode != null

        val initialRoute: ChatRoute = when {
            openGroupSettings -> ChatRoute.GroupSettings
            initialGroupId != null || initialInviteCode != null -> ChatRoute.GroupThread(
                group = GroupItem(
                    id = initialGroupId.orEmpty(),
                    name = initialGroupName,
                    description = initialGroupDesc,
                    avatarUrl = initialGroupAvatar,
                    isPrivate = initialGroupIsPrivate,
                    memberCount = initialGroupMemberCount,
                    isMember = initialGroupIsMember,
                    hasPendingJoinRequest = initialGroupPending
                ),
                focusMessageId = initialFocusMessageId,
                // Push/deep-link entry: privacy + membership are verified
                // against the server before any history renders.
                verified = false,
                inviteCode = initialInviteCode
            )
            initialPartnerId != null -> ChatRoute.DmThread(
                ChatPartner(
                    userId = initialPartnerId,
                    displayName = initialPartnerName,
                    avatarUrl = initialPartnerAvatar
                )
            )
            else -> ChatRoute.Inbox
        }

        setContent {
            BanterLoreTheme {
                var backStack by remember { mutableStateOf(listOf(initialRoute)) }
                var activeInboxTab by androidx.compose.runtime.saveable.rememberSaveable {
                    mutableStateOf(
                        when (intent.getStringExtra(EXTRA_INBOX_TAB)?.uppercase()) {
                            ChatInboxTab.GROUPS.name -> ChatInboxTab.GROUPS
                            ChatInboxTab.COMICS.name -> ChatInboxTab.COMICS
                            else -> ChatInboxTab.CHATS
                        }
                    )
                }
                var activeGroupSubTab by androidx.compose.runtime.saveable.rememberSaveable {
                    mutableStateOf(
                        when (intent.getStringExtra(EXTRA_GROUP_SUB_TAB)?.uppercase()) {
                            GroupSubTab.PRIVATE.name -> GroupSubTab.PRIVATE
                            GroupSubTab.MINE.name -> GroupSubTab.MINE
                            else -> GroupSubTab.PUBLIC
                        }
                    )
                }
                var showLinkedDevicesDialog by remember { mutableStateOf(false) }

                val currentRoute = backStack.last()

                fun push(route: ChatRoute) {
                    val top = backStack.lastOrNull()
                    if (top == route) return
                    // Avoid duplicate thread loops for the same partner/group
                    val duplicate = when {
                        top is ChatRoute.DmThread && route is ChatRoute.DmThread -> top.partner.userId == route.partner.userId
                        top is ChatRoute.GroupThread && route is ChatRoute.GroupThread -> top.group.id == route.group.id
                        else -> false
                    }
                    if (!duplicate) {
                        backStack = backStack + route
                    }
                }

                fun pop() {
                    if (backStack.size > 1) {
                        backStack = backStack.dropLast(1)
                    } else {
                        finish()
                    }
                }

                // Keep Android system Back consistent with the in-screen chat navigation stack.
                // At the root route, allow the Activity's normal Back behavior to finish the screen.
                BackHandler(enabled = backStack.size > 1) {
                    pop()
                }

                LaunchedEffect(currentRoute) {
                    val pid = (currentRoute as? ChatRoute.DmThread)?.partner?.userId
                    activePartnerId = pid
                    NotificationHelper.setActiveChatPartner(this@NativeChatActivity, pid.orEmpty())
                    if (!pid.isNullOrBlank()) {
                        NotificationHelper.clearDmNotificationHistory(this@NativeChatActivity, pid)
                    }
                }

                when (val route = currentRoute) {
                    is ChatRoute.Inbox -> {
                        NativeChatInboxScreen(
                            repository = repository,
                            activeTab = activeInboxTab,
                            onTabChange = { activeInboxTab = it },
                            groupSubTab = activeGroupSubTab,
                            onGroupSubTabChange = { activeGroupSubTab = it },
                            onBack = { finish() },
                            onOpenDmThread = { p -> push(ChatRoute.DmThread(p)) },
                            onOpenGroupThread = { g -> push(ChatRoute.GroupThread(g)) },
                            onOpenNewGroup = { push(ChatRoute.NewGroup) },
                            onOpenMessagingSettings = { push(ChatRoute.MessagingSettings) },
                            onOpenStorySettings = { push(ChatRoute.StorySettings) },
                            onOpenGroupSettings = { push(ChatRoute.GroupSettings) },
                            onOpenStarredMessages = { push(ChatRoute.StarredMessages) },
                            onOpenLinkedDevices = { showLinkedDevicesDialog = true },
                            onOpenProfile = { uid -> openProfile(uid) },
                            onOpenLive = { streamId -> openInMainApp("banterlore://live/$streamId") }
                        )
                    }
                    is ChatRoute.DmThread -> {
                        NativeChatThreadScreen(
                            repository = repository,
                            initialPartner = route.partner,
                            onBack = {
                                if (startedWithThread && backStack.size == 1) finish() else pop()
                            },
                            onOpenProfile = { uid -> openProfile(uid) },
                            onOpenDmSettings = { partner -> push(ChatRoute.DmSettings(partner)) },
                            onOpenStarred = { push(ChatRoute.StarredMessages) }
                        )
                    }
                    is ChatRoute.DmSettings -> {
                        NativeIndividualDmSettingsScreen(
                            repository = repository,
                            partner = route.partner,
                            onBack = { pop() },
                            onOpenProfile = { uid -> openProfile(uid) },
                            onChatsDeleted = { pop() }
                        )
                    }
                    is ChatRoute.GroupThread -> {
                        NativeGroupThreadScreen(
                            repository = repository,
                            initialGroup = route.group,
                            focusMessageId = route.focusMessageId,
                            verified = route.verified,
                            inviteCode = route.inviteCode,
                            onBack = {
                                if (startedWithGroup && backStack.size == 1) finish() else pop()
                            },
                            onOpenGroupSettings = { g -> push(ChatRoute.GroupSettingsDetail(g)) }
                        )
                    }
                    is ChatRoute.GroupSettingsDetail -> {
                        NativeIndividualGroupSettingsScreen(
                            repository = repository,
                            initialGroup = route.group,
                            onBack = { pop() },
                            onGroupUpdated = { updated ->
                                // Sync updated group back into previous GroupThread entry so back return shows fresh state immediately
                                backStack = backStack.map { entry ->
                                    if (entry is ChatRoute.GroupThread && entry.group.id == updated.id) {
                                        entry.copy(group = updated, verified = true)
                                    } else entry
                                }
                            },
                            onGroupDeleted = {
                                val remaining = backStack.dropLastWhile {
                                    it is ChatRoute.GroupSettingsDetail || (it is ChatRoute.GroupThread && it.group.id == route.group.id)
                                }
                                if (remaining.isEmpty()) finish() else backStack = remaining
                            }
                        )
                    }
                    is ChatRoute.NewGroup -> {
                        NativeNewGroupScreen(
                            repository = repository,
                            onBack = { pop() },
                            onGroupCreated = { grp ->
                                backStack = backStack.dropLast(1) + ChatRoute.GroupThread(grp)
                            }
                        )
                    }
                    is ChatRoute.MessagingSettings -> {
                        NativeMessagingSettingsScreen(
                            repository = repository,
                            onBack = { pop() },
                            onOpenGroupSettings = { push(ChatRoute.GroupSettings) },
                            onOpenStorySettings = { push(ChatRoute.StorySettings) }
                        )
                    }
                    is ChatRoute.StorySettings -> {
                        NativeStorySettingsScreen(
                            repository = repository,
                            onBack = { pop() }
                        )
                    }
                    is ChatRoute.GroupSettings -> {
                        NativeGroupSettingsScreen(
                            repository = repository,
                            onBack = { pop() }
                        )
                    }
                    is ChatRoute.StarredMessages -> {
                        NativeStarredMessagesScreen(
                            repository = repository,
                            onBack = { pop() }
                        )
                    }
                }

                if (showLinkedDevicesDialog) {
                    AlertDialog(
                        onDismissRequest = { showLinkedDevicesDialog = false },
                        containerColor = Color.White,
                        title = { Text("Linked Devices", fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary) },
                        text = { Text("Linked devices are available on desktop web at banterlore.app. Your native messages stay synced automatically.", color = ChatPalette.TextSecondary) },
                        confirmButton = {
                            TextButton(onClick = { showLinkedDevicesDialog = false }) {
                                Text("Got it", color = ChatPalette.Emerald, fontWeight = FontWeight.Medium)
                            }
                        }
                    )
                }
            }
        }
    }

    private fun openProfile(userId: String?) {
        val intent = if (userId.isNullOrBlank()) {
            NativeProfileActivity.createOwnIntent(this)
        } else {
            NativeProfileActivity.createUserIntent(this, userId)
        }
        startActivity(intent)
    }

    private fun openInMainApp(deepLink: String) {
        try {
            val i = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(deepLink)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(i)
        } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        activePartnerId?.let { NotificationHelper.setActiveChatPartner(this, it) }
    }

    override fun onPause() {
        NotificationHelper.setActiveChatPartner(this, "")
        super.onPause()
    }

    override fun onDestroy() {
        NotificationHelper.setActiveChatPartner(this, "")
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PARTNER_ID = "partner_id"
        const val EXTRA_PARTNER_NAME = "partner_name"
        const val EXTRA_PARTNER_AVATAR = "partner_avatar"
        const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_GROUP_NAME = "group_name"
        const val EXTRA_GROUP_AVATAR = "group_avatar"
        const val EXTRA_GROUP_DESC = "group_desc"
        const val EXTRA_GROUP_IS_MEMBER = "group_is_member"
        const val EXTRA_GROUP_IS_PRIVATE = "group_is_private"
        const val EXTRA_GROUP_PENDING_REQUEST = "group_pending_request"
        const val EXTRA_GROUP_MEMBER_COUNT = "group_member_count"
        const val EXTRA_FOCUS_MESSAGE_ID = "focus_message_id"
        const val EXTRA_GROUP_INVITE_CODE = "group_invite_code"
        const val EXTRA_INBOX_TAB = "inbox_tab"
        const val EXTRA_GROUP_SUB_TAB = "group_sub_tab"
        const val EXTRA_OPEN_GROUP_SETTINGS = "open_group_settings"

        @JvmStatic
        fun createInboxIntent(context: Context): Intent =
            Intent(context, NativeChatActivity::class.java)

        /** Open Messages directly on the Groups tab (discover / private / mine). */
        @JvmStatic
        @JvmOverloads
        fun createGroupsIntent(
            context: Context,
            subTab: GroupSubTab = GroupSubTab.PUBLIC
        ): Intent = Intent(context, NativeChatActivity::class.java).apply {
            putExtra(EXTRA_INBOX_TAB, ChatInboxTab.GROUPS.name)
            putExtra(EXTRA_GROUP_SUB_TAB, subTab.name)
        }

        /** Open the account-level Group Settings screen. */
        @JvmStatic
        fun createGroupSettingsIntent(context: Context): Intent =
            Intent(context, NativeChatActivity::class.java).apply {
                putExtra(EXTRA_OPEN_GROUP_SETTINGS, true)
            }

        /** Open a group from an exact invite code/link (join UI if needed). */
        @JvmStatic
        fun createGroupInviteIntent(context: Context, inviteCode: String): Intent =
            Intent(context, NativeChatActivity::class.java).apply {
                putExtra(EXTRA_GROUP_INVITE_CODE, inviteCode)
            }

        @JvmStatic
        fun createThreadIntent(
            context: Context,
            partnerId: String,
            partnerName: String = "",
            partnerAvatar: String = ""
        ): Intent = Intent(context, NativeChatActivity::class.java).apply {
            putExtra(EXTRA_PARTNER_ID, partnerId)
            putExtra(EXTRA_PARTNER_NAME, partnerName)
            putExtra(EXTRA_PARTNER_AVATAR, partnerAvatar)
        }

        @JvmStatic
        @JvmOverloads
        fun createGroupThreadIntent(
            context: Context,
            groupId: String,
            groupName: String = "",
            groupAvatar: String = "",
            groupDescription: String = "",
            isMember: Boolean = false,
            isPrivate: Boolean = false,
            hasPendingJoinRequest: Boolean = false,
            memberCount: Int = 1,
            focusMessageId: String = "",
            inviteCode: String = ""
        ): Intent = Intent(context, NativeChatActivity::class.java).apply {
            putExtra(EXTRA_GROUP_ID, groupId)
            putExtra(EXTRA_GROUP_NAME, groupName)
            putExtra(EXTRA_GROUP_AVATAR, groupAvatar)
            putExtra(EXTRA_GROUP_DESC, groupDescription)
            putExtra(EXTRA_GROUP_IS_MEMBER, isMember)
            putExtra(EXTRA_GROUP_IS_PRIVATE, isPrivate)
            putExtra(EXTRA_GROUP_PENDING_REQUEST, hasPendingJoinRequest)
            putExtra(EXTRA_GROUP_MEMBER_COUNT, memberCount)
            if (focusMessageId.isNotBlank()) putExtra(EXTRA_FOCUS_MESSAGE_ID, focusMessageId)
            if (inviteCode.isNotBlank()) putExtra(EXTRA_GROUP_INVITE_CODE, inviteCode)
        }
    }
}
