package com.banterlore.app.player

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.feed.NativeFeedScreen
import com.banterlore.app.feed.SupabaseFeedRepository
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper

class NativeFeedActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repository = SupabaseFeedRepository(this)

        setContent {
            BanterLoreTheme(forceDark = true) {
                NativeFeedScreen(
                    repository = repository,
                    onBack = { finish() }
                )
            }
        }
    }
}
