package com.banterlore.app.search

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.banterlore.app.chat.NativeChatActivity
import com.banterlore.app.feed.NativeFeedActivity
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.FontScaleHelper
import com.banterlore.app.utils.openWebRouteFallback

class NativeSearchActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = SupabaseSearchRepository(this)
        val initialQuery = intent.getStringExtra(EXTRA_QUERY).orEmpty()

        setContent {
            BanterLoreTheme {
                NativeSearchScreen(
                    repository = repository,
                    initialQuery = initialQuery,
                    onBack = { finish() },
                    onOpenUser = { uid ->
                        openWebRouteFallback(this, "/user/$uid")
                    },
                    onOpenPost = { postId ->
                        startActivity(
                            Intent(this, NativeFeedActivity::class.java).apply {
                                putExtra("initial_post_id", postId)
                            }
                        )
                    },
                    onOpenGroup = { groupId ->
                        openWebRouteFallback(this, "/messages?group_id=$groupId")
                    },
                    onOpenMessage = { uid, displayName, avatarUrl ->
                        startActivity(
                            NativeChatActivity.createThreadIntent(
                                this,
                                uid,
                                displayName,
                                avatarUrl.orEmpty()
                            )
                        )
                    },
                    onOpenSubscribe = { uid ->
                        openWebRouteFallback(this, "/user/$uid")
                    },
                    onOpenGroupsDirectory = {
                        openWebRouteFallback(this, "/messages?tab=groups")
                    },
                    onSharePost = { postId, caption ->
                        val preview = caption.trim().take(120)
                        val shareText = if (preview.isNotEmpty()) {
                            "$preview\nhttps://banterlore.com/post/$postId"
                        } else {
                            "Check out this post on BanterLore:\nhttps://banterlore.com/post/$postId"
                        }
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        startActivity(Intent.createChooser(shareIntent, "Share post"))
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_QUERY = "query"

        @JvmStatic
        fun createIntent(context: Context, query: String = ""): Intent =
            Intent(context, NativeSearchActivity::class.java).apply {
                if (query.isNotBlank()) putExtra(EXTRA_QUERY, query)
            }
    }
}
