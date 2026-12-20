package com.banterlore.app.search

import android.content.Context
import android.content.Intent
import android.net.Uri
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
                    onOpenPost = { post ->
                        val rawId = post.id.substringBefore("_c")
                        startActivity(
                            Intent(this, NativeFeedActivity::class.java).apply {
                                putExtra("initial_post_id", rawId)
                                putExtra("preview_user_id", post.userId)
                                putExtra("preview_username", post.authorHandle)
                                putExtra("preview_display_name", post.authorName)
                                putExtra("preview_avatar", post.authorAvatar.orEmpty())
                                putExtra("preview_verified", post.isAuthorVerified)
                                putExtra("preview_caption", post.caption)
                                putExtra("preview_post_type", post.postType)
                                val resolvedMedia = when {
                                    post.isVideo -> post.videoUrl.orEmpty()
                                    post.isSong -> post.audioUrl.orEmpty()
                                    post.imageUrls.isNotEmpty() -> post.imageUrls.first()
                                    else -> post.mediaUrl.orEmpty()
                                }
                                putExtra("preview_media_url", resolvedMedia)
                                putExtra("preview_thumbnail_url", post.posterUrl.orEmpty())
                                putExtra("preview_audio_url", post.audioUrl.orEmpty())
                                putStringArrayListExtra("preview_media_urls", ArrayList(post.imageUrls))
                                putExtra("preview_likes_count", post.likesCount.toInt())
                                putExtra("preview_comments_count", post.commentsCount.toInt())
                                putExtra("preview_reposts_count", post.repostsCount.toInt())
                                putExtra("preview_views_count", post.viewsCount.toInt())
                                putExtra("preview_is_liked", post.isLiked)
                                putExtra("preview_is_reposted", post.isReposted)
                                putExtra("preview_is_following", post.isAuthorFollowing)
                                putExtra("preview_created_at", post.createdAt)
                            }
                        )
                    },
                    onOpenGroup = { groupId ->
                        startActivity(
                            NativeChatActivity.createGroupThreadIntent(
                                this,
                                groupId = groupId
                            )
                        )
                    },
                    onOpenGroupItem = { group ->
                        startActivity(
                            NativeChatActivity.createGroupThreadIntent(
                                this,
                                groupId = group.id,
                                groupName = group.name,
                                groupAvatar = group.avatarUrl.orEmpty(),
                                groupDescription = group.description.orEmpty(),
                                isMember = false
                            )
                        )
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
                    onOpenLiveStream = { _ ->
                        openWebRouteFallback(this, "/live")
                    },
                    onOpenHashtag = { tag ->
                        openWebRouteFallback(this, "/hashtag/${Uri.encode(tag.removePrefix("#"))}")
                    },
                    onOpenSound = { soundId ->
                        openWebRouteFallback(this, "/sound/${Uri.encode(soundId)}")
                    },
                    onOpenCatalogSong = { cat ->
                        openWebRouteFallback(this, "/unavailable-song/${Uri.encode(cat.appleTrackId)}")
                    },
                    onRequireAuth = {
                        openWebRouteFallback(this, "/auth")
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
