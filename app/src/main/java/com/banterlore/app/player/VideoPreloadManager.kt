package com.banterlore.app.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.banterlore.app.cache.BanterLoreMediaCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(UnstableApi::class)
class VideoPreloadManager(private val context: Context) {

    companion object {
        private const val TAG = "VideoPreloadManager"
        // Pre-download first 400 KB (moov header + initial GOP frames) without starving active playback
        const val PRELOAD_BYTES = 400_000L
        // Cap to 1 active hardware decoder at a time so devices/emulators never evict codecs via ResourceManager.
        const val MAX_ACTIVE_DECODERS = 1
    }

    private val preloadScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mediaCache: SimpleCache by lazy { BanterLoreMediaCache.getSimpleCache(context.applicationContext) }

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

    private val activePreloadJobs = ConcurrentHashMap<String, Job>()
    private val cacheBypassedUrls = ConcurrentHashMap.newKeySet<String>()
    // Key players by URL (plus track last-used page index) so list shifts never bind the wrong video
    private val playerPool = ConcurrentHashMap<String, ExoPlayer>()
    private val playerLastIndex = ConcurrentHashMap<String, Int>()

    private fun buildLoadControl(): DefaultLoadControl {
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 10_000,
                /* maxBufferMs = */ 25_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 500
            )
            .setBackBuffer(5_000, /* retainBackBufferFromKeyframe = */ true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }

    /**
     * Windowed Preload Strategy: Preload the first 400 KB for the next 2 videos only,
     * and cancel any out-of-window preload jobs so the active video keeps full bandwidth.
     */
    fun preloadUpcomingVideos(currentIndex: Int, videoUrls: List<String>) {
        if (videoUrls.isEmpty()) return
        val windowStart = currentIndex + 1
        val windowEnd = minOf(currentIndex + 2, videoUrls.lastIndex)
        val wantedUrls = LinkedHashSet<String>()
        if (windowStart <= windowEnd) {
            for (idx in windowStart..windowEnd) {
                val url = videoUrls.getOrNull(idx)?.trim().orEmpty()
                if (url.startsWith("http")) wantedUrls.add(url)
            }
        }

        // Actually cancel out-of-window jobs so they never compete with the currently playing video
        val iterator = activePreloadJobs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!wantedUrls.contains(entry.key)) {
                try { entry.value.cancel() } catch (_: Exception) {}
                iterator.remove()
            }
        }

        for (url in wantedUrls) {
            if (activePreloadJobs.containsKey(url) || cacheBypassedUrls.contains(url)) continue
            if (url.contains(".m3u8", ignoreCase = true)) continue

            val job = preloadScope.launch {
                try {
                    // Skip if the head segment is already cached in SimpleCache under the exact URL key
                    if (mediaCache.isCached(url, 0, PRELOAD_BYTES.coerceAtMost(256_000L))) {
                        return@launch
                    }
                    val dataSpec = DataSpec.Builder()
                        .setUri(Uri.parse(url))
                        .setKey(url)
                        .setLength(PRELOAD_BYTES)
                        .build()

                    val cacheWriter = CacheWriter(
                        cacheDataSourceFactory.createDataSource(),
                        dataSpec,
                        null
                    ) { _, _, _ -> }
                    cacheWriter.cache()
                    Log.d(TAG, "Preloaded head bytes for upcoming video: $url")
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        Log.w(TAG, "Preload failed for $url: ${e.message}")
                    }
                } finally {
                    activePreloadJobs.remove(url)
                }
            }
            activePreloadJobs[url] = job
        }
    }

    fun markCacheBypassed(videoUrl: String) {
        val cleanUrl = videoUrl.trim()
        if (cleanUrl.isNotEmpty()) {
            cacheBypassedUrls.add(cleanUrl)
        }
    }

    /**
     * Obtains or creates a fast-start ExoPlayer keyed by video URL,
     * keeping at most [MAX_ACTIVE_DECODERS] hardware decoders alive around [index].
     */
    fun getOrCreatePlayer(index: Int, videoUrl: String): ExoPlayer {
        val cleanUrl = videoUrl.trim()
        // Cancel any in-flight CacheWriter preload for this exact URL so SimpleCache locks don't stall playback
        activePreloadJobs.remove(cleanUrl)?.let { job ->
            try { job.cancel() } catch (_: Exception) {}
        }
        playerLastIndex[cleanUrl] = index
        cleanUpOutOfWindowPlayers(index)

        return playerPool.getOrPut(cleanUrl) {
            val audioAttributes = androidx.media3.common.AudioAttributes.Builder()
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
            val useDirectHttp = cacheBypassedUrls.contains(cleanUrl) || cleanUrl.contains(".m3u8", ignoreCase = true)
            ExoPlayer.Builder(context, renderersFactory)
                .setLoadControl(buildLoadControl())
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .apply {
                    repeatMode = ExoPlayer.REPEAT_MODE_ONE
                    val mediaItem = MediaItem.Builder()
                        .setUri(cleanUrl)
                        .apply {
                            if (!useDirectHttp) setCustomCacheKey(cleanUrl)
                        }
                        .build()
                    val sourceFactory = if (useDirectHttp) httpMediaSourceFactory else mediaSourceFactory
                    setMediaSource(sourceFactory.createMediaSource(mediaItem))
                    prepare()
                }
        }
    }

    fun getPlayerOrNull(videoUrl: String): ExoPlayer? {
        return playerPool[videoUrl.trim()]
    }

    fun releasePlayer(videoUrl: String) {
        val cleanUrl = videoUrl.trim()
        playerLastIndex.remove(cleanUrl)
        playerPool.remove(cleanUrl)?.let { player ->
            try {
                player.stop()
                player.release()
            } catch (_: Throwable) {}
            Log.d(TAG, "Released decoder for $cleanUrl")
        }
    }

    /**
     * Releases all players except the one for [activeIndex] once scrolling settles,
     * preventing MediaCodec resource manager eviction on devices/emulators with limited decoders.
     */
    fun releaseInactivePlayers(activeIndex: Int) {
        val keysToRemove = playerPool.keys.filter { url ->
            val idx = playerLastIndex[url] ?: return@filter true
            idx != activeIndex
        }
        for (key in keysToRemove) {
            playerLastIndex.remove(key)
            playerPool.remove(key)?.let { player ->
                try {
                    player.stop()
                    player.release()
                } catch (_: Throwable) {}
                Log.d(TAG, "Released inactive decoder for $key (settled at $activeIndex)")
            }
        }
    }

    fun pauseAll() {
        for (player in playerPool.values) {
            try {
                player.playWhenReady = false
                player.pause()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Enforces the decoder limit to prevent Android MediaCodec resource exhaustion.
     */
    private fun cleanUpOutOfWindowPlayers(currentIndex: Int) {
        val keysToRemove = playerPool.keys.filter { url ->
            val idx = playerLastIndex[url] ?: return@filter true
            kotlin.math.abs(idx - currentIndex) > 1
        }.toMutableList()

        // Hard cap so rapid jumping never holds more than MAX_ACTIVE_DECODERS decoders
        val remainingCount = playerPool.size - keysToRemove.size
        if (remainingCount >= MAX_ACTIVE_DECODERS) {
            val extra = playerPool.keys
                .filterNot { keysToRemove.contains(it) }
                .sortedByDescending { kotlin.math.abs((playerLastIndex[it] ?: 0) - currentIndex) }
                .take((remainingCount - MAX_ACTIVE_DECODERS) + 1)
            keysToRemove.addAll(extra)
        }

        for (key in keysToRemove) {
            playerLastIndex.remove(key)
            playerPool.remove(key)?.let { player ->
                try {
                    player.stop()
                    player.release()
                } catch (_: Throwable) {}
                Log.d(TAG, "Released decoder for $key (max $MAX_ACTIVE_DECODERS limit)")
            }
        }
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
            oldPlayer?.let { op ->
                for (i in steps downTo 0) {
                    op.volume = (i.toFloat() / steps)
                    delay(stepTime)
                }
                op.pause()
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
        for (job in activePreloadJobs.values) {
            try { job.cancel() } catch (_: Throwable) {}
        }
        activePreloadJobs.clear()

        for (player in playerPool.values) {
            try {
                player.stop()
                player.release()
            } catch (_: Throwable) {}
        }
        playerPool.clear()
        playerLastIndex.clear()
    }
}
