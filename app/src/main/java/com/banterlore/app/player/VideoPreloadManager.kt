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
import androidx.media3.exoplayer.ExoPlayer
import com.banterlore.app.BanterLoreApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

import com.banterlore.app.cache.BanterLoreMediaCache

@androidx.annotation.OptIn(UnstableApi::class)
class VideoPreloadManager(private val context: Context) {

    companion object {
        private const val TAG = "VideoPreloadManager"
        // Pre-download first 1.5 MB (header + initial GOP frames) for instant 0ms start
        const val PRELOAD_BYTES = 1_500_000L
        const val MAX_ACTIVE_DECODERS = 3
    }

    private val preloadScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mediaCache: SimpleCache by lazy { BanterLoreMediaCache.getSimpleCache(context.applicationContext) }

    private val httpDataSourceFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(10000)
        .setReadTimeoutMs(15000)

    val cacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(mediaCache)
            .setUpstreamDataSourceFactory(httpDataSourceFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private val activePreloadJobs = ConcurrentHashMap<String, Job>()
    private val playerPool = ConcurrentHashMap<Int, ExoPlayer>()

    /**
     * Windowed Preload Strategy: Preload the first 1.5 MB for the next 2-3 videos in the queue
     */
    fun preloadUpcomingVideos(currentIndex: Int, videoUrls: List<String>) {
        // Cancel preloads outside the window
        val windowIndices = (currentIndex + 1..minOf(currentIndex + 3, videoUrls.lastIndex))

        for (idx in windowIndices) {
            val url = videoUrls.getOrNull(idx) ?: continue
            if (activePreloadJobs.containsKey(url)) continue

            val job = preloadScope.launch {
                try {
                    val uri = Uri.parse(url)
                    val dataSpec = DataSpec.Builder()
                        .setUri(uri)
                        .setLength(PRELOAD_BYTES)
                        .build()

                    val cacheWriter = CacheWriter(
                        cacheDataSourceFactory.createDataSource(),
                        dataSpec,
                        null
                    ) { _, bytesCached, _ ->
                        // Preload progress
                    }
                    cacheWriter.cache()
                    Log.d(TAG, "Preloaded 1.5MB for video at index $idx: $url")
                } catch (e: Exception) {
                    Log.w(TAG, "Preload failed for $url: ${e.message}")
                } finally {
                    activePreloadJobs.remove(url)
                }
            }
            activePreloadJobs[url] = job
        }
    }

    /**
     * Obtains or creates an ExoPlayer, ensuring at most 3 hardware decoders exist.
     */
    fun getOrCreatePlayer(index: Int, videoUrl: String): ExoPlayer {
        // Evict players farther than 1 step from index
        cleanUpOutOfWindowPlayers(index)

        return playerPool.getOrPut(index) {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = ExoPlayer.REPEAT_MODE_ONE
                val mediaItem = MediaItem.fromUri(videoUrl)
                val mediaSource = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(cacheDataSourceFactory)
                    .createMediaSource(mediaItem)
                setMediaSource(mediaSource)
                prepare()
            }
        }
    }

    /**
     * Enforces the 3-item decoder limit to prevent Android GPU decoder exhaustion
     */
    private fun cleanUpOutOfWindowPlayers(currentIndex: Int) {
        val keysToRemove = playerPool.keys.filter { it < currentIndex - 1 || it > currentIndex + 1 }
        for (key in keysToRemove) {
            playerPool.remove(key)?.apply {
                stop()
                release()
                Log.d(TAG, "Released decoder for item $key (max $MAX_ACTIVE_DECODERS limit)")
            }
        }
    }

    /**
     * Zero-crossing smooth audio fade down/up between video swipes to eliminate clicks and pops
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
            // Fade down old player
            oldPlayer?.let { op ->
                for (i in steps downTo 0) {
                    op.volume = (i.toFloat() / steps)
                    delay(stepTime)
                }
                op.pause()
            }

            // Fade up new player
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
            job.cancel()
        }
        activePreloadJobs.clear()

        for (player in playerPool.values) {
            player.stop()
            player.release()
        }
        playerPool.clear()
    }
}
