package com.banterlore.app.dashboard

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.feed.NativeFeedActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper

class NativeDashboardActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = SupabaseDashboardRepository(this)

        setContent {
            BanterLoreTheme {
                NativeDashboardScreen(
                    repository = repository,
                    // Withdrawal notifications land on the Monetization
                    // tab (balance, Withdrawal button, request status).
                    initialTab = intent.getStringExtra(EXTRA_INITIAL_TAB) ?: "account",
                    onBack = { finish() },
                    onOpenPost = { postId ->
                        startActivity(Intent(this, NativeFeedActivity::class.java).putExtra("initial_post_id", postId))
                    },
                    onOpenVerification = {
                        startActivity(com.banterlore.app.profile.NativeVerificationActivity.createIntent(this))
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "initial_tab"

        @JvmStatic
        fun createIntent(context: Context): Intent =
            Intent(context, NativeDashboardActivity::class.java)

        @JvmStatic
        fun createIntent(context: Context, initialTab: String): Intent =
            Intent(context, NativeDashboardActivity::class.java)
                .putExtra(EXTRA_INITIAL_TAB, initialTab)
    }
}
