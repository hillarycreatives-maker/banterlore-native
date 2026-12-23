package com.banterlore.app.upload

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.banterlore.app.work.WorkUploadScheduler

/**
 * Compatibility shim for older explicit service intents.
 *
 * All media work is handed to WorkManager. This service no longer uploads bytes,
 * writes post rows, or publishes content itself.
 */
class MediaUploadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val request = intent ?: run {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (request.action) {
            ACTION_FEED_POST -> WorkUploadScheduler.enqueueFeedPostUpload(
                applicationContext,
                request.getStringExtra(EXTRA_MEDIA_PATH) ?: "",
                request.getStringExtra(EXTRA_CONTENT_TYPE) ?: "video",
                request.getStringExtra(EXTRA_CAPTION) ?: "",
                request.getStringExtra(EXTRA_TAGS) ?: "[]"
            )
            ACTION_SONG -> WorkUploadScheduler.enqueueSongUpload(
                applicationContext,
                request.getStringExtra(EXTRA_AUDIO_PATH) ?: "",
                request.getStringExtra(EXTRA_TITLE) ?: "",
                request.getStringExtra(EXTRA_ARTIST) ?: "",
                request.getStringExtra(EXTRA_COVER_PATH) ?: "",
                request.getStringExtra(EXTRA_GENRE) ?: ""
            )
            ACTION_VIDEO_SONG -> WorkUploadScheduler.enqueueVideoSongUpload(
                applicationContext,
                request.getStringExtra(EXTRA_AUDIO_PATH) ?: "",
                request.getStringExtra(EXTRA_VIDEO_PATH) ?: "",
                request.getStringExtra(EXTRA_TITLE) ?: "",
                request.getStringExtra(EXTRA_ARTIST) ?: "",
                request.getStringExtra(EXTRA_COVER_PATH) ?: "",
                request.getStringExtra(EXTRA_GENRE) ?: ""
            )
            ACTION_PRODUCT -> WorkUploadScheduler.enqueueProductUpload(
                applicationContext,
                request.getStringExtra(EXTRA_TITLE) ?: "",
                request.getStringArrayListExtra(EXTRA_MEDIA_PATHS) ?: arrayListOf()
            )
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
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
        private const val EXTRA_MEDIA_PATHS = "media_paths"

        @JvmStatic
        fun startFeedPostUpload(context: Context, mediaPath: String, contentType: String, caption: String, tags: String) {
            WorkUploadScheduler.enqueueFeedPostUpload(context.applicationContext, mediaPath, contentType, caption, tags)
        }

        @JvmStatic
        fun startSongUpload(context: Context, audioPath: String, title: String, artist: String, coverPath: String, genre: String, previewStartMs: Long) {
            WorkUploadScheduler.enqueueSongUpload(context.applicationContext, audioPath, title, artist, coverPath, genre)
        }

        @JvmStatic
        fun startVideoSongUpload(context: Context, audioPath: String, videoPath: String, title: String, artist: String, coverPath: String, genre: String) {
            WorkUploadScheduler.enqueueVideoSongUpload(context.applicationContext, audioPath, videoPath, title, artist, coverPath, genre)
        }

        @JvmStatic
        fun startProductUpload(context: Context, title: String, description: String, price: Double, currency: String, buyLink: String, mediaPaths: ArrayList<String>, isPromoted: Boolean) {
            WorkUploadScheduler.enqueueProductUpload(context.applicationContext, title, mediaPaths)
        }
    }
}
