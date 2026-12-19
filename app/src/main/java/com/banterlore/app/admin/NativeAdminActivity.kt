package com.banterlore.app.admin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.profile.NativeProfileActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper

class NativeAdminActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = SupabaseAdminRepository(this)

        setContent {
            BanterLoreTheme {
                NativeAdminScreen(
                    repository = repository,
                    onBack = { finish() },
                    onOpenUser = { uid ->
                        startActivity(NativeProfileActivity.createUserIntent(this, uid))
                    }
                )
            }
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(context: Context): Intent =
            Intent(context, NativeAdminActivity::class.java)
    }
}
