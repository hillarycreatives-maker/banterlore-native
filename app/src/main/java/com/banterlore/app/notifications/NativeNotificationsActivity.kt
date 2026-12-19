package com.banterlore.app.notifications

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.admin.NativeAdminActivity
import com.banterlore.app.chat.NativeChatActivity
import com.banterlore.app.dashboard.NativeDashboardActivity
import com.banterlore.app.feed.NativeFeedActivity
import com.banterlore.app.profile.NativeProfileActivity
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
        val repository = SupabaseNotificationsRepository(this)

        setContent {
            BanterLoreTheme {
                NativeNotificationsScreen(
                    repository = repository,
                    onBack = { finish() },
                    onOpenAction = { rawUrl -> routeNotificationTarget(rawUrl) }
                )
            }
        }
    }

    private fun routeNotificationTarget(rawUrl: String?) {
        val url = rawUrl?.trim().orEmpty()
        if (url.isBlank()) return
        val path = url.substringAfter("://banterlore.app", url).let {
            if (it.startsWith("http")) android.net.Uri.parse(it).path.orEmpty() else it
        }
        val cleanPath = path.split("?", "#")[0].trim()
        when {
            cleanPath.startsWith("/post/") -> {
                val postId = cleanPath.removePrefix("/post/").trim()
                startActivity(Intent(this, NativeFeedActivity::class.java).putExtra("initial_post_id", postId))
            }
            cleanPath.startsWith("/messages/") -> {
                val partnerId = cleanPath.removePrefix("/messages/").trim()
                if (partnerId.isNotBlank() && partnerId != "groups") {
                    startActivity(NativeChatActivity.createThreadIntent(this, partnerId))
                } else {
                    startActivity(NativeChatActivity.createInboxIntent(this))
                }
            }
            cleanPath == "/messages" -> startActivity(NativeChatActivity.createInboxIntent(this))
            cleanPath.startsWith("/user/") -> {
                val uid = cleanPath.removePrefix("/user/").trim()
                startActivity(NativeProfileActivity.createUserIntent(this, uid))
            }
            cleanPath.startsWith("/profile") -> startActivity(NativeProfileActivity.createOwnIntent(this))
            cleanPath.startsWith("/dashboard") -> startActivity(NativeDashboardActivity.createIntent(this))
            cleanPath.startsWith("/admin") -> startActivity(NativeAdminActivity.createIntent(this))
            else -> openWebRouteFallback(this, url)
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(context: Context): Intent =
            Intent(context, NativeNotificationsActivity::class.java)
    }
}
