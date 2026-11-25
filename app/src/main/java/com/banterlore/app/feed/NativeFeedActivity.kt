package com.banterlore.app.feed

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

class NativeFeedActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context?) {
        super.attachBaseContext(com.banterlore.app.utils.FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repository = SupabaseFeedRepository(this)
        val initialPostId = intent.getStringExtra("initial_post_id")
            ?: intent.data?.getQueryParameter("post_id")
            ?: intent.data?.lastPathSegment?.takeIf { it != "native-feed" }

        com.banterlore.app.update.PlayStoreUpdateManager.checkForUpdates(this)

        setContent {
            com.banterlore.app.utils.FontScaleHelper.LockMediumFontScale {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(0xFFFE2C55),
                        secondary = Color(0xFF25F4EE),
                        background = Color.Black,
                        surface = Color(0xFF16161D)
                    )
                ) {
                    NativeFeedScreen(
                        repository = repository,
                        initialPostId = initialPostId,
                        onBack = { finish() }
                    )
                }
            }
        }
    }
}
