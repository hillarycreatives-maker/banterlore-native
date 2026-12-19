package com.banterlore.app.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import com.banterlore.app.MainActivity
import com.banterlore.app.NotificationHelper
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
        val initialPartnerName = intent.getStringExtra(EXTRA_PARTNER_NAME)?.takeIf { it.isNotBlank() } ?: "BanterLore User"
        val initialPartnerAvatar = intent.getStringExtra(EXTRA_PARTNER_AVATAR)?.takeIf { it.isNotBlank() }

        val startedWithThread = initialPartnerId != null
        val initialPartner = initialPartnerId?.let {
            ChatPartner(
                userId = it,
                displayName = initialPartnerName,
                avatarUrl = initialPartnerAvatar
            )
        }

        setContent {
            FontScaleHelper.LockMediumFontScale {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(0xFFFE2C55),
                        secondary = Color(0xFF25F4EE),
                        background = Color(0xFF0A0A0E),
                        surface = Color(0xFF16161D)
                    )
                ) {
                    var currentPartner by remember { mutableStateOf(initialPartner) }

                    LaunchedEffect(currentPartner?.userId) {
                        val pid = currentPartner?.userId
                        activePartnerId = pid
                        NotificationHelper.setActiveChatPartner(this@NativeChatActivity, pid.orEmpty())
                        if (!pid.isNullOrBlank()) {
                            NotificationHelper.clearDmNotificationHistory(this@NativeChatActivity, pid)
                        }
                    }

                    val p = currentPartner
                    if (p != null) {
                        NativeChatThreadScreen(
                            repository = repository,
                            initialPartner = p,
                            onBack = {
                                if (startedWithThread) finish() else currentPartner = null
                            },
                            onOpenProfile = { uid -> openInMainApp("banterlore://profile/$uid") }
                        )
                    } else {
                        NativeChatInboxScreen(
                            repository = repository,
                            onBack = { finish() },
                            onOpenThread = { selected -> currentPartner = selected },
                            onOpenGroupsWeb = { openInMainApp("banterlore://messages?tab=groups") }
                        )
                    }
                }
            }
        }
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

        @JvmStatic
        fun createInboxIntent(context: Context): Intent =
            Intent(context, NativeChatActivity::class.java)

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
    }
}
