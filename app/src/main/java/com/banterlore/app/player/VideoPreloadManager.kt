package com.banterlore.app.player

import android.content.Context
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.banterlore.app.cache.BanterLoreMediaCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(UnstableApi::class)
class VideoPreloadManager(private val context: Context) {

    companion object {
        private const val TAG = "VideoPreloadManager"
        // Pre-download 2 MB per upcoming post (~5-8s continuous cushion) without starving active playback.
        // Bounded to the next FeedSessionPolicy.MAX_PRELOAD_AHEAD videos on a
        // single precache lane (BanterLoreMediaCache) so background downloads
        // never compete with the playing video for bandwidth.
        const val PRELOAD_BYTES = BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES
        // Cap to 1 active hardware decoder at a time so devices/emulators never evict codecs via ResourceManager.
        const val MAX_ACTIVE_DECODERS = 1
    }

    private val appContext = context.applicationContext
    private val mediaCache: SimpleCache by lazy { BanterLoreMediaCache.getSimpleCache(appContext) }

    private val httpDataSourceFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(15_000)
        .setUserAgent("BanterLoreAndroid/1.0 ExoPlayer")

    val cacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(mediaCache)
            .setUpstreamDataSourceFactory(httpDataSourceFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private val mediaSourceFactory by lazy {
        DefaultMediaSourceFactory(cacheDataSourceFactory)
    }

    private val httpMediaSourceFactory by lazy {
        DefaultMediaSourceFactory(httpDataSourceFactory)
    }

    private val cacheBypassedUrls = ConcurrentHashMap.newKeySet<String>()

    // Single warm pooled ExoPlayer reused across swipes to eliminate per-post MediaCodec init stalls & drift.
    private var pooledPlayer: ExoPlayer? = null
    private var activeUrl: String? = null
    private var activePageIndex: Int = -1
    private var activeBypassCache: Boolean = false

    private fun buildLoadControl(): DefaultLoadControl {
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 12_000,
                /* maxBufferMs = */ 30_000,
                // 200ms start / 1.5s rebuffer thresholds made playback start
                // on a sliver of buffer and stop-start many times a minute on
                // slow networks. A slightly deeper cushion trades a fraction
                // of startup latency for continuous playback.
                /* bufferForPlaybackMs = */ 800,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .setBackBuffer(5_000, /* retainBackBufferFromKeyframe = */ true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }

    private fun ensurePooledPlayer(): ExoPlayer {
        pooledPlayer?.let { return it }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(buildLoadControl())
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                playbackParameters = PlaybackParameters.DEFAULT
            }
            .also { pooledPlayer = it }
    }

    /**
     * Windowed preload: pre-caches 2 MB heads for the next
     * [FeedSessionPolicy.MAX_PRELOAD_AHEAD] upcoming videos through the
     * unified BanterLoreMediaCache queue, automatically cancelling stale
     * out-of-window jobs. The previous next-3 window on two parallel lanes
     * meant up to three downloads (active + 2 precache) shared the link,
     * starving the playing video into repeated rebuffering.
     */
    fun preloadUpcomingVideos(currentIndex: Int, videoUrls: List<String>) {
        val wantedUrls = com.banterlore.app.feed.FeedSessionPolicy
            .preloadWindow(currentIndex, videoUrls, activeUrl)
            .filterNot { cacheBypassedUrls.contains(it) }
        // Passing an empty list also clears stale preloads when the feed reaches its end.
        BanterLoreMediaCache.preCacheMedia(appContext, wantedUrls, PRELOAD_BYTES)
    }

    /** Cancel every background preload (backgrounding / fresh session / account switch). */
    fun cancelPreloads() {
        BanterLoreMediaCache.preCacheMedia(appContext, emptyList(), PRELOAD_BYTES)
    }

    fun markCacheBypassed(videoUrl: String) {
        val cleanUrl = videoUrl.trim()
        if (cleanUrl.isNotEmpty()) {
            cacheBypassedUrls.add(cleanUrl)
            BanterLoreMediaCache.markBypassed(cleanUrl)
        }
    }

    /**
     * Reuses the warm pooled ExoPlayer across page swipes while keeping hardware decoder count at 1.
     */
    fun getOrCreatePlayer(index: Int, videoUrl: String): ExoPlayer {
        val cleanUrl = videoUrl.trim()
        // Immediately yield any background pre-cache for this active URL & warm RAM head
        BanterLoreMediaCache.prioritizeActiveUrl(appContext, cleanUrl)

        val player = ensurePooledPlayer()
        // Do NOT bypass the cache just because a precache was in flight:
        // CacheDataSource reads the partial head and fetches only the rest,
        // while bypassing discarded that progress and downloaded the same
        // bytes twice in parallel (duplicate decode/download contention).
        val shouldBypass = cacheBypassedUrls.contains(cleanUrl) ||
            BanterLoreMediaCache.isBypassed(cleanUrl) ||
            cleanUrl.contains(".m3u8", ignoreCase = true) ||
            cleanUrl.contains(".mpd", ignoreCase = true)

        val needsReload = activeUrl != cleanUrl ||
            activeBypassCache != shouldBypass ||
            player.playbackState == Player.STATE_IDLE ||
            player.playerError != null

        val switchingSource = activeUrl != null && activeUrl != cleanUrl
        activePageIndex = index
        activeUrl = cleanUrl
        activeBypassCache = shouldBypass

        if (needsReload) {
            try {
                if (switchingSource || player.playerError != null) {
                    player.stop()
                    player.clearMediaItems()
                }
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.playbackParameters = PlaybackParameters.DEFAULT
                val mediaItem = MediaItem.Builder()
                    .setUri(cleanUrl)
                    .apply {
                        if (!shouldBypass) setCustomCacheKey(cleanUrl)
                    }
                    .build()
                val sourceFactory = if (shouldBypass) httpMediaSourceFactory else mediaSourceFactory
                player.setMediaSource(sourceFactory.createMediaSource(mediaItem), /* resetPosition = */ true)
                player.prepare()
            } catch (e: Throwable) {
                Log.w(TAG, "Failed preparing pooled player for $cleanUrl: ${e.message}")
            }
        }
        return player
    }

    fun getPlayerOrNull(videoUrl: String): ExoPlayer? {
        val cleanUrl = videoUrl.trim()
        return if (activeUrl == cleanUrl) pooledPlayer else null
    }

    fun pauseIfNotActive(currentActiveUrl: String?) {
        val clean = currentActiveUrl?.trim().orEmpty()
        if (clean.isEmpty() || activeUrl != clean) {
            try {
                pooledPlayer?.let {
                    // Pause only: never write volume here. Volume is the
                    // user's mute state, owned by the feed surface. Zeroing
                    // it on the shared pooled player left the next/returning
                    // video playing muted whenever the surface's volume
                    // effect did not re-run for the same player instance.
                    it.playWhenReady = false
                    it.pause()
                }
            } catch (_: Throwable) {}
        }
    }

    fun releasePlayer(videoUrl: String) {
        val cleanUrl = videoUrl.trim()
        if (activeUrl == cleanUrl) {
            activeUrl = null
            activePageIndex = -1
            pooledPlayer?.let { player ->
                try {
                    player.stop()
                    player.release()
                } catch (_: Throwable) {}
                Log.d(TAG, "Released decoder for $cleanUrl")
            }
            pooledPlayer = null
        }
    }

    /**
     * Keeps the single warm pooled decoder alive when settled on a page,
     * pausing playback only if it belongs to a different index.
     */
    fun releaseInactivePlayers(activeIndex: Int) {
        if (activePageIndex != activeIndex) {
            try {
                pooledPlayer?.let {
                    it.playWhenReady = false
                    it.pause()
                }
            } catch (_: Throwable) {}
        }
    }

    fun pauseAll() {
        try {
            pooledPlayer?.let { player ->
                player.playWhenReady = false
                player.pause()
            }
        } catch (_: Throwable) {}
    }

    /**
     * Zero-crossing smooth audio fade down/up between video swipes to eliminate clicks and pops.
     */
    fun transitionAudioBetweenPlayers(
        oldPlayer: ExoPlayer?,
        newPlayer: ExoPlayer?,
        scope: CoroutineScope,
        durationMs: Long = 80L
    ) {
        scope.launch {
            val steps = 8
            val stepTime = durationMs / steps
            if (oldPlayer != null && oldPlayer !== newPlayer) {
                for (i in steps downTo 0) {
                    oldPlayer.volume = (i.toFloat() / steps)
                    delay(stepTime)
                }
                oldPlayer.pause()
            }
            newPlayer?.let { np ->
                np.volume = 0f
                np.play()
                for (i in 0..steps) {
                    np.volume = (i.toFloat() / steps)
                    delay(stepTime)
                }
                np.volume = 1f
            }
        }
    }

    fun releaseAll() {
        // Cancel the whole preload window, not just the active URL: stale
        // precache jobs otherwise keep downloading behind the next session.
        cancelPreloads()
        activeUrl?.let { BanterLoreMediaCache.cancelPreCache(it) }
        activeUrl = null
        activePageIndex = -1
        pooledPlayer?.let { player ->
            try {
                player.stop()
                player.release()
            } catch (_: Throwable) {}
        }
        pooledPlayer = null
    }
}
