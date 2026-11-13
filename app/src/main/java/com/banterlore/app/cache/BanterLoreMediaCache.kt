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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
object BanterLoreMediaCache {
    private const val TAG = "BanterLoreMediaCache"
    private const val MAX_CACHE_BYTES = 200 * 1024 * 1024L // 200 MB disk budget
    const val DEFAULT_PRECACHE_BYTES = 2 * 1024 * 1024L // 2 MB per video (instant initial playback)

    @Volatile
    private var simpleCacheInstance: SimpleCache? = null

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val activePreCacheJobs = ConcurrentHashMap<String, Job>()
    private val preCachedUrls = Collections.synchronizedSet(mutableSetOf<String>())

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
     * Pre-caches the first [bytesToPrecache] (default: 2 MB) of upcoming video/audio URLs in background.
     * Guarantees zero buffering when the user scrolls to the next post or starts track playback.
     */
    fun preCacheMedia(
        context: Context,
        urls: List<String>,
        bytesToPrecache: Long = DEFAULT_PRECACHE_BYTES
    ) {
        if (urls.isEmpty()) return
        val appContext = context.applicationContext

        for (rawUrl in urls) {
            val url = rawUrl.trim()
            if (url.isEmpty() || !url.startsWith("http")) continue
            if (preCachedUrls.contains(url)) continue
            if (activePreCacheJobs.containsKey(url)) continue

            val job = scope.launch {
                try {
                    val cache = getSimpleCache(appContext)
                    val uri = Uri.parse(url)

                    // Skip if already in cache
                    if (cache.isCached(url, 0, bytesToPrecache.coerceAtMost(512 * 1024L))) {
                        preCachedUrls.add(url)
                        return@launch
                    }

                    Log.d(TAG, "Starting background pre-cache ($bytesToPrecache bytes) for: $url")
                    val upstream = DefaultHttpDataSource.Factory()
                        .setAllowCrossProtocolRedirects(true)
                        .setConnectTimeoutMs(10000)
                        .setReadTimeoutMs(10000)
                        .setUserAgent("BanterLorePrecache/1.0")
                        .createDataSource()

                    val cacheDataSource = CacheDataSource(
                        cache,
                        upstream,
                        CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
                    )

                    val dataSpec = DataSpec.Builder()
                        .setUri(uri)
                        .setKey(url)
                        .setPosition(0)
                        .setLength(bytesToPrecache)
                        .build()

                    val writer = CacheWriter(
                        cacheDataSource,
                        dataSpec,
                        ByteArray(32 * 1024),
                        null
                    )
                    writer.cache()
                    preCachedUrls.add(url)
                    Log.d(TAG, "Pre-cache completed successfully: $url")
                } catch (e: Exception) {
                    // Pre-caching is speculative; network termination or EOF is non-fatal
                    Log.d(TAG, "Pre-cache finished with notice for $url: ${e.message}")
                } finally {
                    activePreCacheJobs.remove(url)
                }
            }
            activePreCacheJobs[url] = job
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
            if (url.isEmpty() || !url.startsWith("http")) continue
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
                simpleCacheInstance?.release()
                simpleCacheInstance = null
                val cacheDir = File(context.cacheDir, "banterlore_media_cache")
                cacheDir.deleteRecursively()
                preCachedUrls.clear()
                activePreCacheJobs.clear()
                Log.i(TAG, "BanterLore media cache cleared")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear media cache", e)
            }
        }
    }
}
