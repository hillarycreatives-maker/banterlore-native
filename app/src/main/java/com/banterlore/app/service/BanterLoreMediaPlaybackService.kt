package com.banterlore.app.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.banterlore.app.BanterLoreApp

@OptIn(UnstableApi::class)
class BanterLoreMediaPlaybackService : MediaSessionService() {

    companion object {
        const val ACTION_PLAY_SONG = "com.banterlore.app.action.PLAY_SONG"
        const val EXTRA_SONG_URL = "extra_song_url"
        const val EXTRA_SONG_TITLE = "extra_song_title"
        const val EXTRA_SONG_ARTIST = "extra_song_artist"
        const val EXTRA_SONG_ARTWORK_URL = "extra_song_artwork_url"

        fun playSong(
            context: Context,
            audioUrl: String,
            title: String,
            artist: String,
            artworkUrl: String? = null
        ) {
            val intent = Intent(context, BanterLoreMediaPlaybackService::class.java).apply {
                action = ACTION_PLAY_SONG
                putExtra(EXTRA_SONG_URL, audioUrl)
                putExtra(EXTRA_SONG_TITLE, title)
                putExtra(EXTRA_SONG_ARTIST, artist)
                if (artworkUrl != null) putExtra(EXTRA_SONG_ARTWORK_URL, artworkUrl)
            }
            context.startService(intent)
        }
    }

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as BanterLoreApp
        val cache = BanterLoreApp.getMediaCache(app)

        val cacheDataSourceFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(androidx.media3.datasource.DefaultHttpDataSource.Factory())

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(cacheDataSourceFactory))
            .build()

        player?.let { p ->
            p.repeatMode = Player.REPEAT_MODE_ALL
            mediaSession = MediaSession.Builder(this, p).build()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PLAY_SONG) {
            val audioUrl = intent.getStringExtra(EXTRA_SONG_URL)
            val title = intent.getStringExtra(EXTRA_SONG_TITLE) ?: "BanterLore Track"
            val artist = intent.getStringExtra(EXTRA_SONG_ARTIST) ?: "BanterLore Artist"
            val artworkUrl = intent.getStringExtra(EXTRA_SONG_ARTWORK_URL)

            if (!audioUrl.isNullOrEmpty() && player != null) {
                val metadata = MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setDisplayTitle(title)
                    .apply {
                        if (!artworkUrl.isNullOrEmpty()) {
                            setArtworkUri(Uri.parse(artworkUrl))
                        }
                    }
                    .build()

                val mediaItem = MediaItem.Builder()
                    .setUri(audioUrl)
                    .setMediaMetadata(metadata)
                    .build()

                player?.apply {
                    setMediaItem(mediaItem)
                    prepare()
                    play()
                }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
