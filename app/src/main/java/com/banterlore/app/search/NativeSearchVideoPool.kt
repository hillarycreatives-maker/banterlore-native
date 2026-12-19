package com.banterlore.app.search

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.banterlore.app.cache.BanterLoreMediaCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Single pooled fast-start ExoPlayer + SimpleCache preloader for inline search video posts.
 * Never blocks the main thread on SimpleCache disk/SQLite initialization, never allocates
 * ExoPlayer/MediaCodec decoders until a video actually becomes active, and guarantees at most
 * ONE inline video plays at any time.
 */
@OptIn(UnstableApi::class)
class NativeSearchVideoPool(private val context: Context) {

    companion object {
        private const val TAG = "NativeSearchVideoPool"
        private const val PRELOAD_BYTES = 400_000L
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val httpFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(12_000)
        .setUserAgent("BanterLoreAndroid/1.0 ExoPlayer")

    @Volatile
    private var cacheFactoryInstance: CacheDataSource.Factory? = null

    @Volatile
    private var cachedMediaSourceFactory: DefaultMediaSourceFactory? = null

    private val httpMediaSourceFactory by lazy {
        DefaultMediaSourceFactory(httpFactory)
    }

    private val preloadJobs = ConcurrentHashMap<String, Job>()
    private val cacheBypassedUrls = ConcurrentHashMap.newKeySet<String>()
    private var prepareJob: Job? = null
    private var retryJob: Job? = null
    private var activeUrl: String? = null
    private var activeUsingCache = false
    private var manuallyPausedPostId: String? = null
    private var decoderRetryAttempts = ConcurrentHashMap<String, Int>()
    private var released = false
    private var playerInstance: ExoPlayer? = null

    private val _activePostId = MutableStateFlow<String?>(null)
    val activePostId: StateFlow<String?> = _activePostId.asStateFlow()

    private val _firstFrameRendered = MutableStateFlow(false)
    val firstFrameRendered: StateFlow<Boolean> = _firstFrameRendered.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _hasError = MutableStateFlow(false)
    val hasError: StateFlow<Boolean> = _hasError.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _playerVersion = MutableStateFlow(0)
    val playerVersion: StateFlow<Int> = _playerVersion.asStateFlow()

    init {
        // Warm up SimpleCache strictly on background IO thread so Main thread never stalls.
        scope.launch {
            runCatching {
                val cache = BanterLoreMediaCache.getSimpleCache(appContext)
                val factory = CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(httpFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                cacheFactoryInstance = factory
                cachedMediaSourceFactory = DefaultMediaSourceFactory(factory)
            }
        }
    }

    fun getPlayerOrNull(): ExoPlayer? = playerInstance

    private fun ensurePlayer(): ExoPlayer {
        playerInstance?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1_500,
                /* maxBufferMs = */ 12_000,
                /* bufferForPlaybackMs = */ 200,
                /* bufferForPlaybackAfterRebufferMs = */ 400
            )
            .setBackBuffer(1_500, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                volume = if (_isMuted.value) 0f else 1f
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        _firstFrameRendered.value = true
                        _isBuffering.value = false
                        _hasError.value = false
                        _activePostId.value?.let { decoderRetryAttempts.remove(it) }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        _isBuffering.value = playbackState == Player.STATE_BUFFERING
                        if (playbackState == Player.STATE_READY) {
                            _hasError.value = false
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _isPlaying.value = isPlaying
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "Inline video error (${error.errorCodeName}): ${error.message}")
                        _isBuffering.value = false
                        val currentId = _activePostId.value
                        val currentUrl = activeUrl
                        if (released || currentId == null || currentUrl == null || manuallyPausedPostId == currentId) {
                            _hasError.value = true
                            return
                        }

                        // 1. If failure happened while reading through cache, immediately fall back to clean HTTP stream
                        if (activeUsingCache && !cacheBypassedUrls.contains(currentUrl)) {
                            cacheBypassedUrls.add(currentUrl)
                            activeUsingCache = false
                            _isBuffering.value = true
                            _hasError.value = false
                            val fallbackItem = MediaItem.Builder().setUri(currentUrl).build()
                            startPlayback(httpMediaSourceFactory, fallbackItem, usingCache = false)
                            return
                        }

                        val isDecoderIssue =
                            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                            (error.message?.contains("resource", ignoreCase = true) == true) ||
                            (error.message?.contains("released", ignoreCase = true) == true)

                        val attempts = decoderRetryAttempts[currentId] ?: 0
                        if (isDecoderIssue && attempts < 2) {
                            decoderRetryAttempts[currentId] = attempts + 1
                            releasePlayerInstanceOnly()
                            _isBuffering.value = true
                            _hasError.value = false
                            val savedId = currentId
                            val savedUrl = currentUrl
                            retryJob?.cancel()
                            retryJob = scope.launch {
                                kotlinx.coroutines.delay(160L)
                                withContext(Dispatchers.Main) {
                                    if (!released && _activePostId.value == savedId && activeUrl == savedUrl) {
                                        val mediaItem = MediaItem.Builder().setUri(savedUrl).build()
                                        startPlayback(httpMediaSourceFactory, mediaItem, usingCache = false)
                                    }
                                }
                            }
                            return
                        }
                        _hasError.value = true
                    }
                })
            }.also {
                playerInstance = it
                _playerVersion.value = _playerVersion.value + 1
            }
    }

    fun setActiveVideo(postId: String?, videoUrl: String?) {
        if (released) return
        val cleanUrl = videoUrl?.trim().takeIf { !it.isNullOrBlank() && it.startsWith("http") }
        if (postId.isNullOrBlank() || cleanUrl == null) {
            prepareJob?.cancel()
            retryJob?.cancel()
            releasePlayerInstanceOnly()
            _activePostId.value = null
            activeUrl = null
            activeUsingCache = false
            _firstFrameRendered.value = false
            _isBuffering.value = false
            _hasError.value = false
            return
        }

        if (_activePostId.value == postId && activeUrl == cleanUrl) {
            val p = playerInstance
            if (p != null) {
                if (manuallyPausedPostId != postId && !p.playWhenReady) {
                    p.volume = if (_isMuted.value) 0f else 1f
                    p.playWhenReady = true
                }
                return
            }
        }

        // Cancel any active CacheWriter job for this exact URL so there is zero span-lock conflict!
        preloadJobs.remove(cleanUrl)?.cancel()
        prepareJob?.cancel()
        retryJob?.cancel()

        manuallyPausedPostId = null
        _activePostId.value = postId
        activeUrl = cleanUrl
        _firstFrameRendered.value = false
        _isBuffering.value = true
        _hasError.value = false

        val bypassCache = cacheBypassedUrls.contains(cleanUrl)
        val mediaItem = if (bypassCache) {
            MediaItem.Builder().setUri(cleanUrl).build()
        } else {
            MediaItem.Builder().setUri(cleanUrl).setCustomCacheKey(cleanUrl).build()
        }

        val readyFactory = if (!bypassCache) cachedMediaSourceFactory else null
        if (readyFactory != null) {
            startPlayback(readyFactory, mediaItem, usingCache = true)
        } else if (!bypassCache && BanterLoreMediaCache.isReady()) {
            prepareJob = scope.launch {
                val factory = runCatching {
                    val cache = BanterLoreMediaCache.getSimpleCache(appContext)
                    CacheDataSource.Factory()
                        .setCache(cache)
                        .setUpstreamDataSourceFactory(httpFactory)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                        .also { cacheFactoryInstance = it }
                        .let { DefaultMediaSourceFactory(it) }
                        .also { cachedMediaSourceFactory = it }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (!released && _activePostId.value == postId && activeUrl == cleanUrl) {
                        if (factory != null) {
                            startPlayback(factory, mediaItem, usingCache = true)
                        } else {
                            startPlayback(httpMediaSourceFactory, MediaItem.Builder().setUri(cleanUrl).build(), usingCache = false)
                        }
                    }
                }
            }
        } else {
            startPlayback(httpMediaSourceFactory, mediaItem, usingCache = false)
        }
    }

    private fun startPlayback(
        factory: DefaultMediaSourceFactory,
        mediaItem: MediaItem,
        usingCache: Boolean
    ) {
        try {
            activeUsingCache = usingCache
            val p = ensurePlayer()
            p.setMediaSource(factory.createMediaSource(mediaItem))
            p.volume = if (_isMuted.value) 0f else 1f
            p.prepare()
            p.playWhenReady = true
        } catch (e: Throwable) {
            Log.w(TAG, "Failed preparing inline video: ${e.message}")
            _isBuffering.value = false
            _hasError.value = true
        }
    }

    fun togglePlayPause(postId: String, videoUrl: String) {
        if (released) return
        if (_activePostId.value != postId) {
            manuallyPausedPostId = null
            setActiveVideo(postId, videoUrl)
            return
        }
        val p = playerInstance ?: run {
            setActiveVideo(postId, videoUrl)
            return
        }
        if (p.playWhenReady && p.isPlaying) {
            manuallyPausedPostId = postId
            p.playWhenReady = false
            p.pause()
        } else {
            manuallyPausedPostId = null
            p.volume = if (_isMuted.value) 0f else 1f
            p.playWhenReady = true
        }
    }

    fun toggleMute() {
        val nextMuted = !_isMuted.value
        _isMuted.value = nextMuted
        try {
            playerInstance?.let { p ->
                p.volume = if (nextMuted) 0f else 1f
                if (!nextMuted && !p.isPlaying && manuallyPausedPostId != _activePostId.value) {
                    p.playWhenReady = true
                }
            }
        } catch (_: Throwable) {}
    }

    fun retryActiveVideo(postId: String, videoUrl: String) {
        if (released) return
        decoderRetryAttempts.remove(postId)
        videoUrl.trim().takeIf { it.startsWith("http") }?.let { cacheBypassedUrls.add(it) }
        manuallyPausedPostId = null
        releasePlayerInstanceOnly()
        activeUrl = null
        _activePostId.value = null
        setActiveVideo(postId, videoUrl)
    }

    /**
     * Releases the ExoPlayer and its hardware MediaCodec immediately on ON_PAUSE/ON_STOP
     * while preserving [activePostId] / [activeUrl] so [resumeIfNeeded] can restore on return.
     */
    fun releaseDecoder() {
        prepareJob?.cancel()
        retryJob?.cancel()
        releasePlayerInstanceOnly()
        _firstFrameRendered.value = false
        _isBuffering.value = false
        _isPlaying.value = false
    }

    fun resumeIfNeeded() {
        if (released) return
        val id = _activePostId.value
        val url = activeUrl
        if (id != null && url != null && playerInstance == null && manuallyPausedPostId != id) {
            setActiveVideo(id, url)
        }
    }

    private fun releasePlayerInstanceOnly() {
        val old = playerInstance
        playerInstance = null
        if (old != null) {
            try {
                old.stop()
                old.release()
            } catch (_: Throwable) {}
        }
        _playerVersion.value = _playerVersion.value + 1
        _isPlaying.value = false
    }

    fun pause() {
        try {
            playerInstance?.let { p ->
                p.playWhenReady = false
                p.pause()
            }
        } catch (_: Throwable) {}
    }

    /**
     * Pre-caches head bytes for up to 2 upcoming video posts so they start quickly without
     * contending with the active video or blocking the UI thread.
     */
    fun preloadUpcoming(videoUrls: List<String>) {
        if (released || videoUrls.isEmpty()) return
        val factory = cacheFactoryInstance ?: return
        if (!BanterLoreMediaCache.isReady()) return

        val wanted = LinkedHashSet<String>()
        videoUrls.asSequence()
            .map { it.trim() }
            .filter {
                it.startsWith("http") &&
                    !it.contains(".m3u8", ignoreCase = true) &&
                    it != activeUrl &&
                    !cacheBypassedUrls.contains(it)
            }
            .take(2)
            .forEach { wanted.add(it) }

        val it = preloadJobs.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in wanted) {
                try { e.value.cancel() } catch (_: Exception) {}
                it.remove()
            }
        }

        for (url in wanted) {
            if (preloadJobs.containsKey(url)) continue
            val job = scope.launch {
                try {
                    val cache = BanterLoreMediaCache.getSimpleCache(appContext)
                    if (cache.isCached(url, 0L, 350_000L)) return@launch
                    val spec = DataSpec.Builder()
                        .setUri(Uri.parse(url))
                        .setKey(url)
                        .setLength(PRELOAD_BYTES)
                        .build()
                    CacheWriter(factory.createDataSource(), spec, null) { _, _, _ -> }.cache()
                } catch (_: Exception) {
                } finally {
                    preloadJobs.remove(url)
                }
            }
            preloadJobs[url] = job
        }
    }

    fun release() {
        released = true
        prepareJob?.cancel()
        retryJob?.cancel()
        preloadJobs.values.forEach { runCatching { it.cancel() } }
        preloadJobs.clear()
        scope.cancel()
        try {
            playerInstance?.stop()
            playerInstance?.release()
        } catch (_: Throwable) {}
        playerInstance = null
    }
}
