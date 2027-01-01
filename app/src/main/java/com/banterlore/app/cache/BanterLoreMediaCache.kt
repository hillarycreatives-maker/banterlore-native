package com.banterlore.app.cache

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
object BanterLoreMediaCache {
    private const val TAG = "BanterLoreMediaCache"
    private const val MAX_CACHE_BYTES = 250 * 1024 * 1024L // 250 MB persistent LRU disk budget
    const val DEFAULT_PRECACHE_BYTES = 2 * 1024 * 1024L    // 2 MB per video head (~5-8s continuous cushion)

    @Volatile
    private var simpleCacheInstance: SimpleCache? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One precache lane only. Two parallel lanes plus the active player
    // meant three downloads sharing the link; the playing video lost and
    // rebuffered repeatedly. The next video still gets its head cached,
    // just never at the active video's expense.
    private val preCacheSemaphore = Semaphore(1)
    private val activePreCacheJobs = ConcurrentHashMap<String, Job>()
    private val activeCacheWriters = ConcurrentHashMap<String, CacheWriter>()
    private val bypassedUrls = ConcurrentHashMap.newKeySet<String>()
    private val preCachedUrls = Collections.synchronizedSet(mutableSetOf<String>())

    @JvmStatic
    fun isReady(): Boolean = simpleCacheInstance != null

    @JvmStatic
    fun isActivelyCaching(url: String): Boolean = activePreCacheJobs.containsKey(url.trim())

    @JvmStatic
    fun markBypassed(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        bypassedUrls.add(clean)
        preCachedUrls.remove(clean)
        cancelPreCache(clean)
    }

    @JvmStatic
    fun isBypassed(url: String): Boolean {
        val clean = url.trim()
        return clean.isNotEmpty() && bypassedUrls.contains(clean)
    }

    @JvmStatic
    fun cancelPreCache(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        activeCacheWriters.remove(clean)?.let { writer ->
            try { writer.cancel() } catch (_: Exception) {}
        }
        activePreCacheJobs.remove(clean)?.let { job ->
            try { job.cancel() } catch (_: Exception) {}
        }
    }

    @JvmStatic
    fun prioritizeActiveUrl(context: Context, url: String) {
        val clean = url.trim()
        if (clean.isEmpty() || !clean.startsWith("http")) return
        cancelPreCache(clean)
        val cache = simpleCacheInstance ?: return
        if (!clean.contains(".m3u8", ignoreCase = true) && !clean.contains(".mpd", ignoreCase = true) && !BanterLoreWebMediaProxy.hasRamVideoHead(clean)) {
            scope.launch {
                try {
                    BanterLoreWebMediaProxy.warmRamVideoHeadFromCache(cache, clean)
                } catch (_: Exception) {}
            }
        }
    }

    @JvmStatic
    fun warmUpAsync(context: Context) {
        if (simpleCacheInstance != null) return
        val appContext = context.applicationContext
        scope.launch {
            try {
                getSimpleCache(appContext)
            } catch (e: Exception) {
                Log.w(TAG, "SimpleCache async warmup notice: ${e.message}")
            }
        }
    }

    @Synchronized
    fun getSimpleCache(context: Context): SimpleCache {
        return simpleCacheInstance ?: synchronized(this) {
            simpleCacheInstance ?: run {
                val cacheDir = File(context.cacheDir, "banterlore_media_cache")
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(cacheDir, evictor, databaseProvider).also {
                    simpleCacheInstance = it
                    Log.i(TAG, "SimpleCache initialized at ${cacheDir.absolutePath} with max size ${MAX_CACHE_BYTES / (1024 * 1024)}MB")
                }
            }
        }
    }

    fun getCacheDataSourceFactory(context: Context): DataSource.Factory {
        val cache = getSimpleCache(context)
        val upstreamFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setUserAgent("BanterLoreAndroid/1.0 ExoPlayerCache")

        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Pre-caches the first [bytesToPrecache] (default: 1.5 MB) of upcoming video/audio URLs in background.
     * Cancels any stale in-flight prefetch jobs that are no longer in the current window so the active
     * video always gets full bandwidth.
     */
    fun preCacheMedia(
        context: Context,
        urls: List<String>,
        bytesToPrecache: Long = DEFAULT_PRECACHE_BYTES
    ) {
        val appContext = context.applicationContext
        // Hard bound at this layer too: the WebView bridge forwards whatever
        // list/byte count the web layer asks for, and an unbounded list
        // queued dozens of background downloads behind the active video.
        val boundedBytes = bytesToPrecache.coerceIn(0L, DEFAULT_PRECACHE_BYTES)
        val orderedWanted = LinkedHashSet<String>()
        for (raw in urls) {
            if (orderedWanted.size >= com.banterlore.app.feed.FeedSessionPolicy.MAX_PRELOAD_AHEAD) break
            val u = raw.trim()
            if (u.startsWith("http") && !u.contains(".mpd", ignoreCase = true)) orderedWanted.add(u)
        }

        // Keep background downloads strictly inside the current look-ahead window.
        // An empty window is meaningful: it must cancel work left over from the prior page.
        activePreCacheJobs.forEach { (url, job) ->
            if (!orderedWanted.contains(url) && activePreCacheJobs.remove(url, job)) {
                activeCacheWriters.remove(url)?.let { writer ->
                    try { writer.cancel() } catch (_: Exception) {}
                }
                try { job.cancel() } catch (_: Exception) {}
            }
        }
        if (orderedWanted.isEmpty()) return

        for (url in orderedWanted) {
            if (bypassedUrls.contains(url)) continue
            if (activePreCacheJobs.containsKey(url)) continue

            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    preCacheSemaphore.withPermit {
                        val cache = getSimpleCache(appContext)
                        if (url.contains(".m3u8", ignoreCase = true)) {
                            // Re-check the first media segment each time: the LRU cache may have
                            // evicted it even though this playlist was previously marked pre-cached.
                            preCacheHlsHeadSegments(cache, url)
                            preCachedUrls.add(url)
                            return@withPermit
                        }

                        // The LRU cache may have evicted an item since it was marked pre-cached.
                        // Verify the on-disk head before skipping a new prefetch.
                        if (preCachedUrls.contains(url)) {
                            val verifyHeadBytes = boundedBytes.coerceAtMost(256 * 1024L)
                            if (verifyHeadBytes > 0L && cache.isCached(url, 0, verifyHeadBytes)) {
                                BanterLoreWebMediaProxy.warmRamVideoHeadFromCache(cache, url)
                                return@withPermit
                            }
                            preCachedUrls.remove(url)
                        }

                        // Skip network download only if full target head window is already cached on disk
                        val verifyBytes = boundedBytes.coerceAtMost(1536 * 1024L)
                        if (cache.isCached(url, 0, verifyBytes)) {
                            BanterLoreWebMediaProxy.warmRamVideoHeadFromCache(cache, url)
                            preCachedUrls.add(url)
                            return@withPermit
                        }

                        Log.d(TAG, "Starting background pre-cache ($boundedBytes bytes) for: $url")
                        // Phase 1: fast 768 KB head first so L1 RAM hit + moov/frames are ready almost immediately
                        val headBytes = boundedBytes.coerceAtMost(768 * 1024L)
                        cacheByteRange(cache, url, headBytes)
                        BanterLoreWebMediaProxy.warmRamVideoHeadFromCache(cache, url)

                        // Phase 2: continue caching the remaining head window up to 2 MB on disk
                        if (boundedBytes > headBytes) {
                            cacheByteRange(cache, url, boundedBytes)
                        }
                        preCachedUrls.add(url)
                        Log.d(TAG, "Pre-cache completed successfully: $url")
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Pre-cache finished with notice for $url: ${e.message}")
                } finally {
                    currentCoroutineContext()[Job]?.let { completedJob ->
                        activePreCacheJobs.remove(url, completedJob)
                    }
                }
            }
            val existingJob = activePreCacheJobs.putIfAbsent(url, job)
            if (existingJob == null) {
                job.start()
            } else {
                job.cancel()
            }
        }
    }

    private fun cacheByteRange(cache: SimpleCache, url: String, bytesToPrecache: Long) {
        val upstream = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(12_000)
            .setUserAgent("BanterLorePrecache/1.0")
            .createDataSource()

        val cacheDataSource = CacheDataSource(
            cache,
            upstream,
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
        )

        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setKey(url)
            .setPosition(0)
            .setLength(bytesToPrecache)
            .build()

        val writer = CacheWriter(cacheDataSource, dataSpec, ByteArray(32 * 1024), null)
        activeCacheWriters[url] = writer
        try {
            writer.cache()
        } finally {
            activeCacheWriters.remove(url, writer)
        }
    }

    private fun preCacheHlsHeadSegments(cache: SimpleCache, playlistUrl: String) {
        try {
            val conn = (URL(playlistUrl).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
            }
            val text = try {
                if (conn.responseCode !in 200..299) return
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val base = URL(playlistUrl)
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
            if (lines.isEmpty()) return
            // If master playlist points to variant .m3u8, recurse one level on first variant
            val firstLine = lines.first()
            if (firstLine.contains(".m3u8", ignoreCase = true)) {
                val variantUrl = URL(base, firstLine).toString()
                preCacheHlsHeadSegments(cache, variantUrl)
                return
            }
            // Cache first media segment (.ts / .m4s) for instant HLS start without bandwidth contention
            for (seg in lines.take(1)) {
                val segUrl = URL(base, seg).toString()
                if (!cache.isCached(segUrl, 0, 64 * 1024L)) {
                    cacheByteRange(cache, segUrl, 1536 * 1024L)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "HLS head precache notice for $playlistUrl: ${e.message}")
        }
    }

    /**
     * Synchronous/suspend pre-cache entry point used by WorkManager's MediaPreCacheWorker
     * so pre-caching completes cleanly within the constrained background job window.
     */
    suspend fun preCacheMediaBlocking(
        context: Context,
        urls: List<String>,
        bytesToPrecache: Long = DEFAULT_PRECACHE_BYTES
    ) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext
        val appContext = context.applicationContext
        val cache = getSimpleCache(appContext)
        val upstream = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10000)
            .setReadTimeoutMs(10000)
            .setUserAgent("BanterLorePrecache/1.0")
            .createDataSource()

        for (rawUrl in urls) {
            val url = rawUrl.trim()
            if (url.isEmpty() || !url.startsWith("http") || url.contains(".mpd", ignoreCase = true)) continue
            if (preCachedUrls.contains(url)) continue
            try {
                if (cache.isCached(url, 0, bytesToPrecache.coerceAtMost(512 * 1024L))) {
                    preCachedUrls.add(url)
                    continue
                }
                val cacheDataSource = CacheDataSource(
                    cache,
                    upstream,
                    CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
                )
                val dataSpec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setKey(url)
                    .setPosition(0)
                    .setLength(bytesToPrecache)
                    .build()
                CacheWriter(cacheDataSource, dataSpec, ByteArray(32 * 1024), null).cache()
                preCachedUrls.add(url)
            } catch (e: Exception) {
                Log.d(TAG, "WorkManager pre-cache notice for $url: ${e.message}")
            }
        }
    }

    /**
     * Checks whether the media header/preview is already locally cached.
     */
    fun isCached(context: Context, url: String, checkBytes: Long = 256 * 1024L): Boolean {
        return try {
            val cache = getSimpleCache(context)
            cache.isCached(url, 0, checkBytes)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Clears all cached media files and resets the directory.
     */
    fun clearCache(context: Context) {
        scope.launch {
            try {
                // Stop writers before releasing SimpleCache so no background job can write into
                // a cache instance that is being torn down.
                activeCacheWriters.values.forEach { writer ->
                    try { writer.cancel() } catch (_: Exception) {}
                }
                activePreCacheJobs.values.forEach { job ->
                    try { job.cancel() } catch (_: Exception) {}
                }
                activeCacheWriters.clear()
                activePreCacheJobs.clear()
                BanterLoreWebMediaProxy.clearRamVideoHeads()
                simpleCacheInstance?.release()
                simpleCacheInstance = null
                val cacheDir = File(context.cacheDir, "banterlore_media_cache")
                cacheDir.deleteRecursively()
                preCachedUrls.clear()
                Log.i(TAG, "BanterLore media cache cleared")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear media cache", e)
            }
        }
    }
}
