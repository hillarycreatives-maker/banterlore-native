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
        @JvmStatic
        fun createIntent(context: Context): Intent =
            Intent(context, NativeDashboardActivity::class.java)
    }
}
