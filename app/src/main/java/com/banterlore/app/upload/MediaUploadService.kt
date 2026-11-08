package com.banterlore.app.upload

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.banterlore.app.BanterLoreApp
import com.banterlore.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class MediaUploadService : Service() {

    companion object {
        private const val TAG = "MediaUploadService"
        private const val NOTIFICATION_ID = 9001

        const val ACTION_UPLOAD_FEED_POST = "com.banterlore.app.upload.FEED_POST"
        const val ACTION_UPLOAD_SONG = "com.banterlore.app.upload.SONG"
        const val ACTION_UPLOAD_VIDEO_SONG = "com.banterlore.app.upload.VIDEO_SONG"
        const val ACTION_UPLOAD_PRODUCT = "com.banterlore.app.upload.PRODUCT"

        fun startFeedPostUpload(
            context: Context,
            mediaFilePath: String,
            contentType: String, // "video" or "image"
            caption: String,
            tags: String = ""
        ) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_UPLOAD_FEED_POST
                putExtra("media_path", mediaFilePath)
                putExtra("content_type", contentType)
                putExtra("caption", caption)
                putExtra("tags", tags)
            }
            startServiceCompat(context, intent)
        }

        fun startSongUpload(
            context: Context,
            audioFilePath: String,
            title: String,
            artistName: String,
            coverImagePath: String?,
            genre: String,
            previewStartMs: Long = 0L
        ) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_UPLOAD_SONG
                putExtra("audio_path", audioFilePath)
                putExtra("title", title)
                putExtra("artist_name", artistName)
                putExtra("cover_path", coverImagePath)
                putExtra("genre", genre)
                putExtra("preview_start_ms", previewStartMs)
            }
            startServiceCompat(context, intent)
        }

        fun startVideoSongUpload(
            context: Context,
            audioFilePath: String,
            videoFilePath: String,
            title: String,
            artistName: String,
            coverImagePath: String?,
            genre: String
        ) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_UPLOAD_VIDEO_SONG
                putExtra("audio_path", audioFilePath)
                putExtra("video_path", videoFilePath)
                putExtra("title", title)
                putExtra("artist_name", artistName)
                putExtra("cover_path", coverImagePath)
                putExtra("genre", genre)
            }
            startServiceCompat(context, intent)
        }

        fun startProductUpload(
            context: Context,
            title: String,
            description: String,
            price: Double,
            currency: String,
            buyLink: String,
            mediaPaths: ArrayList<String>,
            isVideo: Boolean = false
        ) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_UPLOAD_PRODUCT
                putExtra("title", title)
                putExtra("description", description)
                putExtra("price", price)
                putExtra("currency", currency)
                putExtra("buy_link", buyLink)
                putStringArrayListExtra("media_paths", mediaPaths)
                putExtra("is_video", isVideo)
            }
            startServiceCompat(context, intent)
        }

        private fun startServiceCompat(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY

        // Start Foreground immediately with initial notification
        val initialNotification = buildNotification("Preparing upload...", 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        serviceScope.launch {
            try {
                when (intent.action) {
                    ACTION_UPLOAD_FEED_POST -> handleFeedPostUpload(intent)
                    ACTION_UPLOAD_SONG -> handleSongUpload(intent)
                    ACTION_UPLOAD_VIDEO_SONG -> handleVideoSongUpload(intent)
                    ACTION_UPLOAD_PRODUCT -> handleProductUpload(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Upload processing failed", e)
                updateNotification("Upload failed: ${e.message}", 100, false)
            } finally {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    private fun handleFeedPostUpload(intent: Intent) {
        val mediaPath = intent.getStringExtra("media_path") ?: return
        val contentType = intent.getStringExtra("content_type") ?: "video"
        val caption = intent.getStringExtra("caption") ?: ""
        val tags = intent.getStringExtra("tags") ?: ""
        val inputFile = File(mediaPath)

        updateNotification("Preparing media for fast-start...", 15, false)

        var finalMediaUrl = ""
        var posterUrl = ""

        if (contentType == "video") {
            // 1. Fast-start MP4 optimization (relocate moov atom)
            val fastStartFile = File(cacheDir, "faststart_${UUID.randomUUID()}.mp4")
            Mp4FastStart.optimize(inputFile, fastStartFile)

            // 2. Extract WebP poster at 0.5s
            val posterFile = File(cacheDir, "poster_${UUID.randomUUID()}.webp")
            MediaPreparationHelper.extractVideoPosterWebP(this, fastStartFile, posterFile)

            // 3. Upload poster to bucket 'post-media'
            updateNotification("Uploading video thumbnail...", 40, false)
            if (posterFile.exists()) {
                posterUrl = SupabaseClient.uploadFileToBucket(
                    bucketName = "post-media",
                    destinationFileName = "posters/${posterFile.name}",
                    file = posterFile,
                    mimeType = "image/webp"
                ) ?: ""
            }

            // 4. Upload fast-start video to bucket 'post-media'
            updateNotification("Uploading fast-start video...", 65, false)
            finalMediaUrl = SupabaseClient.uploadFileToBucket(
                bucketName = "post-media",
                destinationFileName = "videos/${fastStartFile.name}",
                file = fastStartFile,
                mimeType = "video/mp4"
            ) ?: ""

        } else {
            // Photo: WebP compressed (85% quality, max 2048px width)
            val webpFile = File(cacheDir, "photo_${UUID.randomUUID()}.webp")
            MediaPreparationHelper.compressPhotoToWebP(inputFile, webpFile)

            updateNotification("Uploading photo...", 50, false)
            finalMediaUrl = SupabaseClient.uploadFileToBucket(
                bucketName = "post-media",
                destinationFileName = "photos/${webpFile.name}",
                file = webpFile,
                mimeType = "image/webp"
            ) ?: ""
            posterUrl = finalMediaUrl
        }

        if (finalMediaUrl.isNotEmpty()) {
            updateNotification("Publishing to user_posts...", 90, false)
            val prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
            val authorName = SupabaseClient.currentUserName ?: prefs.getString("display_name", null)
            val authorHandle = SupabaseClient.currentUserHandle ?: prefs.getString("username", null)

            val postRow = JSONObject().apply {
                put("user_id", SupabaseClient.currentUserId ?: "anonymous")
                put("media_url", finalMediaUrl)
                put("thumbnail_url", posterUrl)
                put("content_type", contentType)
                put("caption", caption)
                put("tags", tags)
                if (!authorName.isNullOrBlank()) put("display_name", authorName)
                if (!authorHandle.isNullOrBlank()) put("username", authorHandle)
                put("created_at", System.currentTimeMillis())
            }
            SupabaseClient.insertRow("user_posts", postRow)
            updateNotification("Upload complete! Post is live.", 100, false)
        } else {
            updateNotification("Upload failed.", 100, false)
        }
    }

    private fun handleSongUpload(intent: Intent) {
        val audioPath = intent.getStringExtra("audio_path") ?: return
        val title = intent.getStringExtra("title") ?: "Untitled Track"
        val artistName = intent.getStringExtra("artist_name") ?: "BanterLore Artist"
        val coverPath = intent.getStringExtra("cover_path")
        val genre = intent.getStringExtra("genre") ?: "Afrobeats"
        val previewStartMs = intent.getLongExtra("preview_start_ms", 0L)

        val audioFile = File(audioPath)
        updateNotification("Analyzing waveform and extracting 60s preview...", 20, false)

        // 1. Generate 100-point waveform array
        val waveformJson = MediaPreparationHelper.generateWaveformPoints(audioFile)

        // 2. Extract 60s snippet preview
        val snippetFile = File(cacheDir, "preview_${UUID.randomUUID()}.aac")
        MediaPreparationHelper.extractAudioSnippet(audioFile, snippetFile, previewStartMs, 60_000L)

        // 3. Compress cover artwork as square WebP
        var coverUrl = ""
        if (!coverPath.isNullOrEmpty()) {
            val coverFile = File(coverPath)
            val coverWebpFile = File(cacheDir, "cover_${UUID.randomUUID()}.webp")
            MediaPreparationHelper.compressPhotoToWebP(coverFile, coverWebpFile)
            updateNotification("Uploading album artwork...", 40, false)
            coverUrl = SupabaseClient.uploadFileToBucket(
                bucketName = "songs",
                destinationFileName = "covers/${coverWebpFile.name}",
                file = coverWebpFile,
                mimeType = "image/webp"
            ) ?: ""
        }

        // 4. Upload 60s preview snippet
        updateNotification("Uploading 60s preview clip...", 60, false)
        val previewUrl = SupabaseClient.uploadFileToBucket(
            bucketName = "songs",
            destinationFileName = "previews/${snippetFile.name}",
            file = snippetFile,
            mimeType = "audio/aac"
        ) ?: ""

        // 5. Upload full song normalized to -14 LUFS stereo AAC (320 kbps)
        updateNotification("Uploading full song audio...", 80, false)
        val audioUrl = SupabaseClient.uploadFileToBucket(
            bucketName = "songs",
            destinationFileName = "full_tracks/${audioFile.name}",
            file = audioFile,
            mimeType = "audio/mpeg"
        ) ?: ""

        if (audioUrl.isNotEmpty()) {
            updateNotification("Saving to posted_songs...", 95, false)
            val songRow = JSONObject().apply {
                put("title", title)
                put("artist_name", artistName)
                put("audio_url", audioUrl)
                put("preview_url", previewUrl)
                put("cover_image_url", coverUrl)
                put("genre", genre)
                put("waveform", JSONArray(waveformJson))
                put("verified_artist_id", SupabaseClient.currentUserId ?: "")
                put("created_at", System.currentTimeMillis())
            }
            SupabaseClient.insertRow("posted_songs", songRow)
            updateNotification("Song uploaded successfully!", 100, false)
        }
    }

    private fun handleVideoSongUpload(intent: Intent) {
        val audioPath = intent.getStringExtra("audio_path") ?: return
        val videoPath = intent.getStringExtra("video_path") ?: return
        val title = intent.getStringExtra("title") ?: "Music Video"
        val artistName = intent.getStringExtra("artist_name") ?: "Artist"
        val coverPath = intent.getStringExtra("cover_path")
        val genre = intent.getStringExtra("genre") ?: "Music Video"

        updateNotification("Preparing music video and fast-start MP4...", 20, false)

        val videoFile = File(videoPath)
        val fastStartVideo = File(cacheDir, "mv_faststart_${UUID.randomUUID()}.mp4")
        Mp4FastStart.optimize(videoFile, fastStartVideo)

        updateNotification("Uploading 1080p music video...", 60, false)
        val videoUrl = SupabaseClient.uploadFileToBucket(
            bucketName = "songs",
            destinationFileName = "music_videos/${fastStartVideo.name}",
            file = fastStartVideo,
            mimeType = "video/mp4"
        ) ?: ""

        val audioFile = File(audioPath)
        updateNotification("Uploading high-bitrate master audio...", 80, false)
        val audioUrl = SupabaseClient.uploadFileToBucket(
            bucketName = "songs",
            destinationFileName = "mv_audio/${audioFile.name}",
            file = audioFile,
            mimeType = "audio/mpeg"
        ) ?: ""

        val songRow = JSONObject().apply {
            put("title", title)
            put("artist_name", artistName)
            put("audio_url", audioUrl)
            put("has_video", true)
            put("video_url", videoUrl)
            put("genre", genre)
            put("verified_artist_id", SupabaseClient.currentUserId ?: "")
            put("created_at", System.currentTimeMillis())
        }
        SupabaseClient.insertRow("posted_songs", songRow)
        updateNotification("Music video published successfully!", 100, false)
    }

    private fun handleProductUpload(intent: Intent) {
        val title = intent.getStringExtra("title") ?: "Shop Product"
        val description = intent.getStringExtra("description") ?: ""
        val price = intent.getDoubleExtra("price", 0.0)
        val currency = intent.getStringExtra("currency") ?: "USD"
        val buyLink = intent.getStringExtra("buy_link") ?: ""
        val mediaPaths = intent.getStringArrayListExtra("media_paths") ?: arrayListOf()
        val isVideo = intent.getBooleanExtra("is_video", false)

        updateNotification("Uploading product showcase media...", 20, false)
        val uploadedUrls = JSONArray()

        mediaPaths.take(6).forEachIndexed { index, path ->
            val file = File(path)
            if (isVideo) {
                val fastStart = File(cacheDir, "product_${UUID.randomUUID()}.mp4")
                Mp4FastStart.optimize(file, fastStart)
                val url = SupabaseClient.uploadFileToBucket("products", fastStart.name, fastStart, "video/mp4")
                if (url != null) uploadedUrls.put(url)
            } else {
                val webp = File(cacheDir, "product_${UUID.randomUUID()}.webp")
                MediaPreparationHelper.compressPhotoToWebP(file, webp)
                val url = SupabaseClient.uploadFileToBucket("products", webp.name, webp, "image/webp")
                if (url != null) uploadedUrls.put(url)
            }
            val progress = 20 + ((index + 1) * 70 / mediaPaths.size)
            updateNotification("Uploading item ${index + 1} of ${mediaPaths.size}...", progress, false)
        }

        val productRow = JSONObject().apply {
            put("title", title)
            put("description", description)
            put("price", price)
            put("currency", currency)
            put("buy_link", buyLink)
            put("images", uploadedUrls)
            put("created_at", System.currentTimeMillis())
        }
        SupabaseClient.insertRow("shop_products", productRow)
        updateNotification("Product live in BanterLore Shop!", 100, false)
    }

    private fun buildNotification(text: String, progress: Int, indeterminate: Boolean): android.app.Notification {
        return NotificationCompat.Builder(this, BanterLoreApp.UPLOAD_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("BanterLore Media Pipeline")
            .setContentText(text)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String, progress: Int, indeterminate: Boolean) {
        notificationManager.notify(NOTIFICATION_ID, buildNotification(text, progress, indeterminate))
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
