package com.banterlore.app.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class BanterLoreMediaPlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val cacheFactory = com.banterlore.app.cache.BanterLoreMediaCache.getCacheDataSourceFactory(this)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(cacheFactory)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
        player = p
        mediaSession = MediaSession.Builder(this, p).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val audioUrl = intent?.getStringExtra(EXTRA_AUDIO_URL)
        if (!audioUrl.isNullOrEmpty()) {
            val title = intent.getStringExtra(EXTRA_TITLE) ?: "BanterLore Track"
            val artist = intent.getStringExtra(EXTRA_ARTIST) ?: "BanterLore Artist"
            val artwork = intent.getStringExtra(EXTRA_ARTWORK)

            val metadata = MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .apply {
                    if (!artwork.isNullOrEmpty()) {
                        setArtworkUri(Uri.parse(artwork))
                    }
                }
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(audioUrl)
                .setMediaMetadata(metadata)
                .build()

            player?.let { p ->
                p.setMediaItem(mediaItem)
                p.prepare()
                p.play()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        player = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_AUDIO_URL = "audio_url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_ARTWORK = "artwork"

        @JvmStatic
        fun playSong(context: Context, audioUrl: String, title: String, artist: String, artworkUrl: String?) {
            com.banterlore.app.player.NativeAudioManager.play(
                context = context,
                audioUrl = audioUrl,
                title = title,
                artist = artist,
                artworkUrl = artworkUrl.orEmpty()
            )
        }

        @JvmStatic
        fun pauseSong() {
            com.banterlore.app.player.NativeAudioManager.pause()
        }

        @JvmStatic
        fun stopSong() {
            com.banterlore.app.player.NativeAudioManager.stop()
        }
    }
}
