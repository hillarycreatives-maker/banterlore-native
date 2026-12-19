package com.banterlore.app.feed

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.BanterLoreTheme
import com.banterlore.app.utils.BanterThemePrefs

class NativeFeedActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context?) {
        super.attachBaseContext(com.banterlore.app.utils.FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SupabaseClient.init(this)

        val repository = SupabaseFeedRepository(this)
        val initialPostId = intent.getStringExtra("initial_post_id")
            ?: intent.data?.getQueryParameter("post_id")
            ?: intent.data?.lastPathSegment?.takeIf { it != "native-feed" }

        val previewMediaUrl = intent.getStringExtra("preview_media_url").orEmpty()
        val previewMediaUrls = intent.getStringArrayListExtra("preview_media_urls") ?: emptyList()
        val previewCaption = intent.getStringExtra("preview_caption").orEmpty()
        val initialPreviewPost = if (!initialPostId.isNullOrBlank() &&
            (previewMediaUrl.isNotBlank() || previewMediaUrls.isNotEmpty() || previewCaption.isNotBlank())
        ) {
            val postType = intent.getStringExtra("preview_post_type").orEmpty().ifBlank { "video" }
            val displayName = intent.getStringExtra("preview_display_name").orEmpty().ifBlank { "Creator" }
            FeedPost(
                id = initialPostId,
                userId = intent.getStringExtra("preview_user_id").orEmpty(),
                username = intent.getStringExtra("preview_username").orEmpty(),
                displayName = displayName,
                userAvatar = intent.getStringExtra("preview_avatar")?.ifBlank { null },
                isVerified = intent.getBooleanExtra("preview_verified", false),
                caption = previewCaption,
                soundTitle = "Original Sound",
                soundArtist = displayName,
                mediaUrl = previewMediaUrl,
                mediaUrls = previewMediaUrls,
                thumbnailUrl = intent.getStringExtra("preview_thumbnail_url")?.ifBlank { null },
                audioUrl = intent.getStringExtra("preview_audio_url")?.ifBlank { null },
                postType = postType,
                likesCount = intent.getIntExtra("preview_likes_count", 0).coerceAtLeast(0),
                commentsCount = intent.getIntExtra("preview_comments_count", 0).coerceAtLeast(0),
                repostsCount = intent.getIntExtra("preview_reposts_count", 0).coerceAtLeast(0),
                viewsCount = intent.getIntExtra("preview_views_count", 0).coerceAtLeast(0),
                isLiked = intent.getBooleanExtra("preview_is_liked", false),
                isReposted = intent.getBooleanExtra("preview_is_reposted", false),
                isFollowing = intent.getBooleanExtra("preview_is_following", false),
                createdAt = intent.getStringExtra("preview_created_at").orEmpty()
            )
        } else {
            null
        }

        com.banterlore.app.update.PlayStoreUpdateManager.checkForUpdates(this)

        setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            var isDarkMode by remember { mutableStateOf(BanterThemePrefs.isDarkModeForViewer(this@NativeFeedActivity)) }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        isDarkMode = BanterThemePrefs.isDarkModeForViewer(this@NativeFeedActivity)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            BanterLoreTheme(forceDark = isDarkMode) {
                NativeFeedScreen(
                    repository = repository,
                    initialPostId = initialPostId,
                    initialPreviewPost = initialPreviewPost,
                    onBack = { finish() }
                )
            }
        }
    }
}
