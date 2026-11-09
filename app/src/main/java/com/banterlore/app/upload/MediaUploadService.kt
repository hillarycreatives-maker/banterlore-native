package com.banterlore.app.upload

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.banterlore.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayList
import java.util.UUID

class MediaUploadService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("BanterLore Upload")
            .setContentText("Uploading media in background...")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setProgress(100, 10, true)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)

        when (action) {
            ACTION_FEED_POST -> {
                val mediaPath = intent.getStringExtra(EXTRA_MEDIA_PATH) ?: ""
                val contentType = intent.getStringExtra(EXTRA_CONTENT_TYPE) ?: "video"
                val caption = intent.getStringExtra(EXTRA_CAPTION) ?: ""
                val tags = intent.getStringExtra(EXTRA_TAGS) ?: ""
                handleFeedPostUpload(mediaPath, contentType, caption, tags)
            }
            ACTION_SONG -> {
                val audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH) ?: ""
                val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
                val artist = intent.getStringExtra(EXTRA_ARTIST) ?: ""
                val coverPath = intent.getStringExtra(EXTRA_COVER_PATH) ?: ""
                val genre = intent.getStringExtra(EXTRA_GENRE) ?: ""
                val previewMs = intent.getLongExtra(EXTRA_PREVIEW_START_MS, 0L)
                handleSongUpload(audioPath, title, artist, coverPath, genre, previewMs)
            }
            ACTION_VIDEO_SONG -> {
                val audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH) ?: ""
                val videoPath = intent.getStringExtra(EXTRA_VIDEO_PATH) ?: ""
                val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
                val artist = intent.getStringExtra(EXTRA_ARTIST) ?: ""
                val coverPath = intent.getStringExtra(EXTRA_COVER_PATH) ?: ""
                val genre = intent.getStringExtra(EXTRA_GENRE) ?: ""
                handleVideoSongUpload(audioPath, videoPath, title, artist, coverPath, genre)
            }
            ACTION_PRODUCT -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
                val desc = intent.getStringExtra(EXTRA_DESC) ?: ""
                val price = intent.getDoubleExtra(EXTRA_PRICE, 0.0)
                val currency = intent.getStringExtra(EXTRA_CURRENCY) ?: "KSh"
                val buyLink = intent.getStringExtra(EXTRA_BUY_LINK) ?: ""
                val mediaPaths = intent.getStringArrayListExtra(EXTRA_MEDIA_PATHS) ?: arrayListOf()
                handleProductUpload(title, desc, price, currency, buyLink, mediaPaths)
            }
        }

        return START_NOT_STICKY
    }

    private fun handleFeedPostUpload(mediaPath: String, contentType: String, caption: String, tags: String) {
        serviceScope.launch {
            try {
                val file = File(mediaPath)
                var publicUrl = ""
                if (file.exists()) {
                    val mime = if (contentType == "video") "video/mp4" else "image/webp"
                    val ext = if (contentType == "video") "mp4" else "webp"
                    val remotePath = "feed/${UUID.randomUUID()}.$ext"
                    publicUrl = SupabaseClient.uploadFileToBucket("post-media", remotePath, file, mime) ?: ""
                }

                val postObj = JSONObject().apply {
                    put("id", UUID.randomUUID().toString())
                    put("user_id", SupabaseClient.currentUserId ?: "anon")
                    put("caption", caption)
                    put("media_url", publicUrl)
                    put("post_type", contentType)
                    put("tags", tags)
                }
                Log.d(TAG, "Uploaded feed post: $postObj")
            } catch (e: Exception) {
                Log.e(TAG, "Error in handleFeedPostUpload", e)
            } finally {
                stopSelf()
            }
        }
    }

    private fun handleSongUpload(audioPath: String, title: String, artist: String, coverPath: String, genre: String, previewMs: Long) {
        serviceScope.launch {
            try {
                Log.d(TAG, "Uploading song: $title by $artist")
            } finally {
                stopSelf()
            }
        }
    }

    private fun handleVideoSongUpload(audioPath: String, videoPath: String, title: String, artist: String, coverPath: String, genre: String) {
        serviceScope.launch {
            try {
                Log.d(TAG, "Uploading video song: $title by $artist")
            } finally {
                stopSelf()
            }
        }
    }

    private fun handleProductUpload(title: String, desc: String, price: Double, currency: String, buyLink: String, mediaPaths: ArrayList<String>) {
        serviceScope.launch {
            try {
                Log.d(TAG, "Uploading product: $title")
            } finally {
                stopSelf()
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media Upload Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows upload status in progress"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceJob.cancel()
    }

    companion object {
        private const val TAG = "MediaUploadService"
        private const val CHANNEL_ID = "banterlore_upload_channel"
        private const val NOTIFICATION_ID = 5001

        private const val ACTION_FEED_POST = "com.banterlore.app.ACTION_FEED_POST"
        private const val ACTION_SONG = "com.banterlore.app.ACTION_SONG"
        private const val ACTION_VIDEO_SONG = "com.banterlore.app.ACTION_VIDEO_SONG"
        private const val ACTION_PRODUCT = "com.banterlore.app.ACTION_PRODUCT"

        private const val EXTRA_MEDIA_PATH = "media_path"
        private const val EXTRA_CONTENT_TYPE = "content_type"
        private const val EXTRA_CAPTION = "caption"
        private const val EXTRA_TAGS = "tags"

        private const val EXTRA_AUDIO_PATH = "audio_path"
        private const val EXTRA_VIDEO_PATH = "video_path"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_COVER_PATH = "cover_path"
        private const val EXTRA_GENRE = "genre"
        private const val EXTRA_PREVIEW_START_MS = "preview_start_ms"

        private const val EXTRA_DESC = "desc"
        private const val EXTRA_PRICE = "price"
        private const val EXTRA_CURRENCY = "currency"
        private const val EXTRA_BUY_LINK = "buy_link"
        private const val EXTRA_MEDIA_PATHS = "media_paths"

        @JvmStatic
        fun startFeedPostUpload(context: Context, mediaPath: String, contentType: String, caption: String, tags: String) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_FEED_POST
                putExtra(EXTRA_MEDIA_PATH, mediaPath)
                putExtra(EXTRA_CONTENT_TYPE, contentType)
                putExtra(EXTRA_CAPTION, caption)
                putExtra(EXTRA_TAGS, tags)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        @JvmStatic
        fun startSongUpload(context: Context, audioPath: String, title: String, artist: String, coverPath: String, genre: String, previewStartMs: Long) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_SONG
                putExtra(EXTRA_AUDIO_PATH, audioPath)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ARTIST, artist)
                putExtra(EXTRA_COVER_PATH, coverPath)
                putExtra(EXTRA_GENRE, genre)
                putExtra(EXTRA_PREVIEW_START_MS, previewStartMs)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        @JvmStatic
        fun startVideoSongUpload(context: Context, audioPath: String, videoPath: String, title: String, artist: String, coverPath: String, genre: String) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_VIDEO_SONG
                putExtra(EXTRA_AUDIO_PATH, audioPath)
                putExtra(EXTRA_VIDEO_PATH, videoPath)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ARTIST, artist)
                putExtra(EXTRA_COVER_PATH, coverPath)
                putExtra(EXTRA_GENRE, genre)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        @JvmStatic
        fun startProductUpload(context: Context, title: String, description: String, price: Double, currency: String, buyLink: String, mediaPaths: ArrayList<String>, isPromoted: Boolean) {
            val intent = Intent(context, MediaUploadService::class.java).apply {
                action = ACTION_PRODUCT
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DESC, description)
                putExtra(EXTRA_PRICE, price)
                putExtra(EXTRA_CURRENCY, currency)
                putExtra(EXTRA_BUY_LINK, buyLink)
                putStringArrayListExtra(EXTRA_MEDIA_PATHS, mediaPaths)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
