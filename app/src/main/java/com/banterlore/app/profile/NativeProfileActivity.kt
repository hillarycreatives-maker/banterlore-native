package com.banterlore.app.profile

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import com.banterlore.app.admin.NativeAdminActivity
import com.banterlore.app.chat.NativeChatActivity
import com.banterlore.app.dashboard.NativeDashboardActivity
import com.banterlore.app.feed.NativeFeedActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper
import com.banterlore.app.utils.openWebRouteFallback
import kotlinx.coroutines.launch

class NativeProfileActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repository = SupabaseProfileRepository(this)
        val targetUserId = intent.getStringExtra(EXTRA_USER_ID)?.takeIf { it.isNotBlank() }
        val startMode = intent.getStringExtra(EXTRA_MODE).orEmpty()

        setContent {
            BanterLoreTheme {
                val scope = rememberCoroutineScope()
                var bundle by remember { mutableStateOf<ProfileBundle?>(null) }
                var loading by remember { mutableStateOf(true) }
                var errorMessage by remember { mutableStateOf<String?>(null) }
                var inSettings by remember {
                    mutableStateOf(
                        startMode == MODE_SETTINGS || startMode == MODE_BLOCKED || startMode == MODE_TRANSACTIONS
                    )
                }

                fun reload() {
                    scope.launch {
                        loading = true
                        errorMessage = null
                        repository.loadProfile(targetUserId).fold(
                            onSuccess = { bundle = it },
                            onFailure = { errorMessage = it.message ?: "Unable to load profile" }
                        )
                        loading = false
                    }
                }

                LaunchedEffect(targetUserId) { reload() }

                BackHandler(enabled = inSettings && startMode.isEmpty()) {
                    inSettings = false
                }

                val currentProfile = bundle?.profile
                if (startMode == MODE_BLOCKED) {
                    LaunchedEffect(Unit) {
                        openWebRouteFallback(this@NativeProfileActivity, "/blocked-users?force_web=1", saveReturnOrigin = false)
                        finish()
                    }
                } else if (startMode == MODE_TRANSACTIONS) {
                    LaunchedEffect(Unit) {
                        openWebRouteFallback(this@NativeProfileActivity, "/transactions?force_web=1", saveReturnOrigin = false)
                        finish()
                    }
                } else if (inSettings && currentProfile != null) {
                    NativeSettingsScreen(
                        initialProfile = currentProfile,
                        initialSubPage = SettingsSubPage.MAIN,
                        repository = repository,
                        onBack = { if (startMode.isBlank()) inSettings = false else finish() },
                        onSaved = { reload() },
                        onOpenDashboard = { startActivity(NativeDashboardActivity.createIntent(this)) },
                        onOpenAdmin = { startActivity(NativeAdminActivity.createIntent(this)) },
                        onOpenVerification = { startActivity(NativeVerificationActivity.createIntent(this)) },
                        onSignedOut = { finish() }
                    )
                } else {
                    NativeProfileScreen(
                        bundle = bundle,
                        loading = loading,
                        errorMessage = errorMessage,
                        repository = repository,
                        onRetry = { reload() },
                        onBack = { finish() },
                        onOpenSettings = { inSettings = true },
                        onOpenBlockedUsers = { startActivity(createBlockedUsersIntent(this)) },
                        onOpenTransactions = { startActivity(createTransactionsIntent(this)) },
                        onOpenDashboard = { startActivity(NativeDashboardActivity.createIntent(this)) },
                        onOpenAdmin = { startActivity(NativeAdminActivity.createIntent(this)) },
                        onOpenMessage = { uid, name, avatar ->
                            startActivity(NativeChatActivity.createThreadIntent(this, uid, name, avatar ?: ""))
                        },
                        onOpenPost = { postId ->
                            startActivity(Intent(this, NativeFeedActivity::class.java).putExtra("initial_post_id", postId))
                        },
                        onProfileMutated = { updated -> bundle = updated }
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_USER_ID = "user_id"
        const val EXTRA_MODE = "mode"
        const val MODE_SETTINGS = "settings"
        const val MODE_BLOCKED = "blocked"
        const val MODE_TRANSACTIONS = "transactions"

        @JvmStatic
        fun createOwnIntent(context: Context): Intent =
            Intent(context, NativeProfileActivity::class.java)

        @JvmStatic
        fun createUserIntent(context: Context, userIdOrUsername: String): Intent =
            Intent(context, NativeProfileActivity::class.java).putExtra(EXTRA_USER_ID, userIdOrUsername)

        @JvmStatic
        fun createSettingsIntent(context: Context): Intent =
            Intent(context, NativeProfileActivity::class.java).putExtra(EXTRA_MODE, MODE_SETTINGS)

        @JvmStatic
        fun createBlockedUsersIntent(context: Context): Intent =
            Intent(context, NativeProfileActivity::class.java).putExtra(EXTRA_MODE, MODE_BLOCKED)

        @JvmStatic
        fun createTransactionsIntent(context: Context): Intent =
            Intent(context, NativeProfileActivity::class.java).putExtra(EXTRA_MODE, MODE_TRANSACTIONS)
    }
}
