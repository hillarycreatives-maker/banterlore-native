package com.banterlore.app.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.banterlore.app.feed.NativeFeedScreen
import com.banterlore.app.feed.SupabaseFeedRepository

class NativeFeedActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repository = SupabaseFeedRepository(this)

        setContent {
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
                    onBack = { finish() }
                )
            }
        }
    }
}
