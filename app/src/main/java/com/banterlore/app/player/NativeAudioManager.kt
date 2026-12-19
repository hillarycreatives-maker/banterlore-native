package com.banterlore.app.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import com.banterlore.app.cache.BanterLoreMediaCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

data class NativeAudioState(
    val trackId: String = "",
    val url: String = "",
    val title: String = "",
    val artist: String = "",
    val artworkUrl: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isMuted: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("trackId", trackId)
        put("url", url)
        put("title", title)
        put("artist", artist)
        put("artworkUrl", artworkUrl)
        put("isPlaying", isPlaying)
        put("isBuffering", isBuffering)
        put("isMuted", isMuted)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        if (!error.isNullOrBlank()) put("error", error)
    }.toString()
}

/**
 * Play-policy-safe native Media3 ExoPlayer audio engine backed by SimpleCache and MediaSession.
 * Handles hardware audio focus, headset unplug pause, clip-window looping, and instant replay
 * without requiring FOREGROUND_SERVICE permissions.
 */
@OptIn(UnstableApi::class)
object NativeAudioManager {

    private const val TAG = "NativeAudioManager"
    private const val TICK_INTERVAL_MS = 250L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    private var currentUrl: String = ""
    private var currentTrackId: String = ""
    private var currentTitle: String = ""
    private var currentArtist: String = ""
    private var currentArtworkUrl: String = ""
    private var clipStartMs: Long = 0L
    private var clipEndMs: Long = 0L
    private var loopEnabled: Boolean = true
    private var isMuted: Boolean = false
    private var lastError: String? = null
    private var retriedOnce: Boolean = false

    private val _state = MutableStateFlow(NativeAudioState())
    val state: StateFlow<NativeAudioState> = _state.asStateFlow()

    private val listeners = CopyOnWriteArraySet<(NativeAudioState) -> Unit>()

    private val progressTicker = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (clipEndMs > clipStartMs && p.isPlaying) {
                val pos = p.currentPosition
                if (pos >= clipEndMs) {
                    if (loopEnabled) {
                        p.seekTo(clipStartMs)
                    } else {
                        p.pause()
                    }
                }
            }
            emitState()
            if (p.isPlaying || p.playbackState == Player.STATE_BUFFERING) {
                mainHandler.postDelayed(this, TICK_INTERVAL_MS)
            }
        }
    }

    @JvmStatic
    fun addStateListener(listener: (NativeAudioState) -> Unit) {
        listeners.add(listener)
        listener(_state.value)
    }

    @JvmStatic
    fun removeStateListener(listener: (NativeAudioState) -> Unit) {
        listeners.remove(listener)
    }

    private fun ensurePlayer(context: Context): ExoPlayer {
        val existing = player
        if (existing != null) return existing

        val ctx = context.applicationContext
        appContext = ctx

        val cacheFactory = BanterLoreMediaCache.getCacheDataSourceFactory(ctx)
        val mediaSourceFactory = DefaultMediaSourceFactory(cacheFactory)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(8_000, 30_000, 350, 1_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exo = ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                emitState()
                mainHandler.removeCallbacks(progressTicker)
                if (isPlaying) {
                    mainHandler.postDelayed(progressTicker, TICK_INTERVAL_MS)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    lastError = null
                    retriedOnce = false
                } else if (playbackState == Player.STATE_ENDED && loopEnabled) {
                    exo.seekTo(clipStartMs.coerceAtLeast(0L))
                    exo.play()
                }
                emitState()
                mainHandler.removeCallbacks(progressTicker)
                if (exo.isPlaying || playbackState == Player.STATE_BUFFERING) {
                    mainHandler.postDelayed(progressTicker, TICK_INTERVAL_MS)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "NativeAudioManager playback error: ${error.errorCodeName} - ${error.message}")
                if (!retriedOnce && currentUrl.isNotBlank()) {
                    retriedOnce = true
                    exo.prepare()
                    exo.playWhenReady = true
                    exo.play()
                } else {
                    lastError = error.localizedMessage ?: "Audio playback failed"
                    emitState()
                }
            }
        })

        try {
            mediaSession?.release()
            mediaSession = MediaSession.Builder(ctx, exo)
                .setId("banterlore_native_audio")
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "MediaSession init notice: ${e.message}")
        }

        player = exo
        return exo
    }

    @JvmStatic
    @JvmOverloads
    fun play(
        context: Context,
        audioUrl: String,
        title: String = "",
        artist: String = "",
        artworkUrl: String = "",
        trackId: String = "",
        clipStartMs: Long = 0L,
        clipEndMs: Long = 0L,
        loop: Boolean = true,
        muted: Boolean = false
    ) {
        val cleanUrl = audioUrl.trim()
        if (cleanUrl.isEmpty()) return
        runOnMain {
            val exo = ensurePlayer(context)
            val sameItem = cleanUrl == currentUrl && clipStartMs == this.clipStartMs && clipEndMs == this.clipEndMs
            currentUrl = cleanUrl
            currentTrackId = trackId.ifBlank { cleanUrl }
            currentTitle = title.ifBlank { "BanterLore Track" }
            currentArtist = artist.ifBlank { "BanterLore" }
            currentArtworkUrl = artworkUrl
            this.clipStartMs = clipStartMs.coerceAtLeast(0L)
            this.clipEndMs = clipEndMs.coerceAtLeast(0L)
            this.loopEnabled = loop
            this.isMuted = muted
            lastError = null
            retriedOnce = false

            exo.volume = if (muted) 0f else 1f
            exo.repeatMode = if (loop && clipEndMs <= clipStartMs) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

            if (sameItem && exo.playbackState != Player.STATE_IDLE && exo.playbackState != Player.STATE_ENDED) {
                exo.playWhenReady = true
                exo.play()
                emitState()
                return@runOnMain
            }

            val metadata = MediaMetadata.Builder()
                .setTitle(currentTitle)
                .setArtist(currentArtist)
                .apply {
                    if (artworkUrl.startsWith("http")) {
                        setArtworkUri(Uri.parse(artworkUrl))
                    }
                }
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(cleanUrl)
                .setCustomCacheKey(cleanUrl)
                .setMediaId(currentTrackId)
                .setMediaMetadata(metadata)
                .build()

            exo.setMediaItem(mediaItem, this.clipStartMs)
            exo.prepare()
            exo.playWhenReady = true
            exo.play()
            emitState()
            mainHandler.removeCallbacks(progressTicker)
            mainHandler.postDelayed(progressTicker, TICK_INTERVAL_MS)
        }
    }

    @JvmStatic
    fun pause() {
        runOnMain {
            player?.let {
                it.playWhenReady = false
                it.pause()
                emitState()
            }
            mainHandler.removeCallbacks(progressTicker)
        }
    }

    @JvmStatic
    fun resume() {
        runOnMain {
            player?.let {
                if (it.playbackState == Player.STATE_IDLE && currentUrl.isNotBlank()) {
                    it.prepare()
                }
                it.playWhenReady = true
                it.play()
                emitState()
                mainHandler.removeCallbacks(progressTicker)
                mainHandler.postDelayed(progressTicker, TICK_INTERVAL_MS)
            }
        }
    }

    @JvmStatic
    fun seekTo(positionMs: Long) {
        runOnMain {
            player?.let {
                val target = positionMs.coerceAtLeast(clipStartMs)
                val bounded = if (clipEndMs > clipStartMs) target.coerceAtMost(clipEndMs) else target
                it.seekTo(bounded)
                emitState()
            }
        }
    }

    @JvmStatic
    fun setMuted(muted: Boolean) {
        runOnMain {
            isMuted = muted
            player?.volume = if (muted) 0f else 1f
            emitState()
        }
    }

    @JvmStatic
    fun stop() {
        runOnMain {
            mainHandler.removeCallbacks(progressTicker)
            player?.let {
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
            }
            currentUrl = ""
            currentTrackId = ""
            currentTitle = ""
            currentArtist = ""
            currentArtworkUrl = ""
            clipStartMs = 0L
            clipEndMs = 0L
            lastError = null
            emitState()
        }
    }

    @JvmStatic
    fun release() {
        runOnMain {
            mainHandler.removeCallbacks(progressTicker)
            try {
                mediaSession?.release()
            } catch (_: Exception) {}
            mediaSession = null
            try {
                player?.release()
            } catch (_: Exception) {}
            player = null
            currentUrl = ""
            currentTrackId = ""
            lastError = null
            emitState()
        }
    }

    @JvmStatic
    fun getStateJson(): String = _state.value.toJson()

    private fun emitState() {
        val p = player
        val duration = if (p != null && p.duration > 0 && p.duration != C.TIME_UNSET) p.duration else 0L
        val pos = if (p != null) p.currentPosition.coerceAtLeast(0L) else 0L
        val snapshot = NativeAudioState(
            trackId = currentTrackId,
            url = currentUrl,
            title = currentTitle,
            artist = currentArtist,
            artworkUrl = currentArtworkUrl,
            isPlaying = p?.isPlaying == true,
            isBuffering = p?.playbackState == Player.STATE_BUFFERING,
            isMuted = isMuted,
            positionMs = pos,
            durationMs = duration,
            error = lastError
        )
        _state.value = snapshot
        for (l in listeners) {
            try {
                l(snapshot)
            } catch (e: Exception) {
                Log.w(TAG, "Audio listener notice: ${e.message}")
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
