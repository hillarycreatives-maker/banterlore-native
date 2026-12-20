package com.banterlore.app.notifications

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.admin.NativeAdminActivity
import com.banterlore.app.chat.NativeChatActivity
import com.banterlore.app.dashboard.NativeDashboardActivity
import com.banterlore.app.feed.NativeFeedActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper
import com.banterlore.app.utils.openWebRouteFallback

class NativeNotificationsActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val expectedUid = intent.getStringExtra(EXTRA_EXPECTED_UID)?.trim().orEmpty()
        com.banterlore.app.upload.SupabaseClient.init(this)
        val activeUid = com.banterlore.app.upload.SupabaseClient.currentUserId?.trim().orEmpty()
        if (expectedUid.isNotEmpty() && activeUid.isNotEmpty() && expectedUid != activeUid) {
            finish()
            return
        }
        val repository = SupabaseNotificationsRepository(this)
        val initialRoute = intent.getStringExtra(EXTRA_INITIAL_ROUTE).orEmpty()
        val showVerify = initialRoute.contains("verification-badge-details")
        val showRecovery = initialRoute.contains("open-recovery-phone")

        setContent {
            BanterLoreTheme {
                NativeNotificationsScreen(
                    repository = repository,
                    initialShowVerificationModal = showVerify,
                    initialShowRecoveryDialog = showRecovery,
                    onBack = { finish() },
                    onOpenAction = { rawUrl -> routeNotificationTarget(rawUrl) }
                )
            }
        }
    }

    private fun routeNotificationTarget(rawUrl: String?) {
        val url = rawUrl?.trim().orEmpty()
        if (url.isBlank()) return
        val uri = runCatching {
            Uri.parse(if (url.startsWith("http")) url else "https://banterlore.app$url")
        }.getOrNull()
        val cleanPath = uri?.path.orEmpty().trim()
        val openComments = uri?.getQueryParameter("openComments") == "1"
        val commentId = uri?.getQueryParameter("comment").orEmpty()

        when {
            cleanPath.startsWith("/post/") -> {
                val postId = cleanPath.removePrefix("/post/").split("/")[0].trim()
                if (openComments || commentId.isNotBlank()) {
                    openWebRouteFallback(this, url)
                } else {
                    startActivity(Intent(this, NativeFeedActivity::class.java).putExtra("initial_post_id", postId))
                }
            }
            cleanPath.startsWith("/song/") -> {
                openWebRouteFallback(this, url)
            }
            cleanPath.startsWith("/live") -> {
                openWebRouteFallback(this, url)
            }
            cleanPath.startsWith("/messages/groups/") -> {
                val groupId = cleanPath.removePrefix("/messages/groups/").split("/")[0].trim()
                if (groupId.isNotBlank()) {
                    startActivity(NativeChatActivity.createGroupThreadIntent(this, groupId))
                } else {
                    startActivity(NativeChatActivity.createInboxIntent(this))
                }
            }
            cleanPath.startsWith("/messages/") -> {
                val partnerId = cleanPath.removePrefix("/messages/").split("/")[0].trim()
                if (partnerId.isNotBlank() && partnerId != "groups" && partnerId != "group" && partnerId != "settings") {
                    startActivity(NativeChatActivity.createThreadIntent(this, partnerId))
                } else {
                    startActivity(NativeChatActivity.createInboxIntent(this))
                }
            }
            cleanPath == "/messages" -> startActivity(NativeChatActivity.createInboxIntent(this))
            cleanPath.startsWith("/user/") -> {
                val uid = cleanPath.removePrefix("/user/").split("/")[0].trim()
                openWebRouteFallback(this, "/user/$uid")
            }
            cleanPath.startsWith("/profile") -> openWebRouteFallback(this, "/profile?force_web=1")
            cleanPath.startsWith("/dashboard") -> openWebRouteFallback(this, "/dashboard?force_web=1")
            cleanPath.startsWith("/admin") -> startActivity(NativeAdminActivity.createIntent(this))
            else -> openWebRouteFallback(this, url)
        }
    }

    companion object {
        const val EXTRA_INITIAL_ROUTE = "initial_route"
        const val EXTRA_EXPECTED_UID = "expected_uid"

        @JvmStatic
        fun createIntent(context: Context): Intent =
            Intent(context, NativeNotificationsActivity::class.java)

        @JvmStatic
        fun createIntent(context: Context, initialRoute: String?): Intent =
            Intent(context, NativeNotificationsActivity::class.java).apply {
                if (!initialRoute.isNullOrBlank()) putExtra(EXTRA_INITIAL_ROUTE, initialRoute)
            }

        @JvmStatic
        fun createIntent(context: Context, initialRoute: String?, expectedUid: String?): Intent =
            Intent(context, NativeNotificationsActivity::class.java).apply {
                if (!initialRoute.isNullOrBlank()) putExtra(EXTRA_INITIAL_ROUTE, initialRoute)
                if (!expectedUid.isNullOrBlank()) putExtra(EXTRA_EXPECTED_UID, expectedUid.trim())
            }
    }
}
