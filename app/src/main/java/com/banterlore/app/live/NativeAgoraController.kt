package com.banterlore.app.live

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcConnection
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.RtcEngineEx
import io.agora.rtc2.video.CameraCapturerConfiguration
import io.agora.rtc2.video.VideoCanvas
import io.agora.rtc2.video.VideoEncoderConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure native Android Agora RTC 4.5.1 controller — ZERO WebView compositing.
 *
 * Uses Android's raw camera directly through Agora (no custom camera filters/modifications),
 * and strictly waits for SurfaceHolder.surfaceCreated / TextureView.onSurfaceTextureAvailable
 * before binding VideoCanvas so Agora NEVER renders to an uninitialized 0x0 surface.
 */
class NativeAgoraController(
    appContext: Context,
    private val onTokenWillExpire: (channelName: String, isSecondary: Boolean) -> Unit = { _, _ -> }
) {
    private val safeAppContext: Context = appContext.applicationContext ?: appContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow(AgoraStatusState())
    val state: StateFlow<AgoraStatusState> = _state.asStateFlow()

    @Volatile
    private var rtcEngine: RtcEngineEx? = null
    @Volatile
    private var secondaryConnection: RtcConnection? = null
    @Volatile
    private var boundLocalView: View? = null
    @Volatile
    private var shouldRunLocalPreview: Boolean = false
    private val previewRequestSeq = AtomicLong(0L)
    private val primaryRequestSeq = AtomicLong(0L)
    private val secondaryRequestSeq = AtomicLong(0L)

    private val primaryHandler = object : IRtcEngineEventHandler() {
        override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
            Log.d(TAG, "Joined primary channel=$channel uid=$uid (${elapsed}ms)")
            _state.update {
                it.copy(
                    channelJoined = true,
                    channelName = channel.orEmpty(),
                    localUid = uid,
                    connectionStateText = "Live",
                    errorMessage = null
                )
            }
        }

        override fun onConnectionStateChanged(state: Int, reason: Int) {
            val label = when (state) {
                Constants.CONNECTION_STATE_CONNECTED -> "Live"
                Constants.CONNECTION_STATE_CONNECTING -> "Loading..."
                Constants.CONNECTION_STATE_RECONNECTING -> "Loading..."
                Constants.CONNECTION_STATE_FAILED -> "Connection failed ($reason)"
                else -> "Offline"
            }
            _state.update { cur ->
                cur.copy(
                    connectionStateText = label,
                    errorMessage = if (state == Constants.CONNECTION_STATE_FAILED) {
                        "Livestream connection failed (code $reason). Tap Retry."
                    } else cur.errorMessage
                )
            }
        }

        override fun onLocalVideoStateChanged(source: Constants.VideoSourceType?, state: Int, error: Int) {
            Log.d(TAG, "Local video state=$state error=$error source=$source")
            when (state) {
                Constants.LOCAL_VIDEO_STREAM_STATE_CAPTURING,
                Constants.LOCAL_VIDEO_STREAM_STATE_ENCODING -> {
                    _state.update { it.copy(previewActive = true, errorMessage = null) }
                }
                Constants.LOCAL_VIDEO_STREAM_STATE_FAILED -> {
                    val msg = when (error) {
                        2 -> "Camera permission denied. Allow Camera in phone Settings."
                        3 -> "Camera is busy in another app. Close other camera apps and tap Retry."
                        4 -> "Camera capture failed (code $error). Tap Retry."
                        5 -> "Video encoder failed (code $error). Tap Retry."
                        else -> "Camera error (code $error). Tap Retry."
                    }
                    _state.update { it.copy(previewActive = false, errorMessage = msg) }
                }
            }
        }

        override fun onUserJoined(uid: Int, elapsed: Int) {
            Log.d(TAG, "Primary remote user joined uid=$uid")
            _state.update { it.copy(remotePrimaryUids = it.remotePrimaryUids + uid) }
        }

        override fun onFirstRemoteVideoDecoded(uid: Int, width: Int, height: Int, elapsed: Int) {
            Log.d(TAG, "Primary first remote video uid=$uid ${width}x${height}")
            _state.update { it.copy(remotePrimaryUids = it.remotePrimaryUids + uid) }
        }

        override fun onUserOffline(uid: Int, reason: Int) {
            Log.d(TAG, "Primary remote user offline uid=$uid reason=$reason")
            _state.update { it.copy(remotePrimaryUids = it.remotePrimaryUids - uid) }
        }

        override fun onTokenPrivilegeWillExpire(token: String?) {
            val ch = _state.value.channelName
            if (ch.isNotBlank()) onTokenWillExpire(ch, false)
        }

        override fun onError(err: Int) {
            Log.e(TAG, "Agora primary onError code=$err")
            val human = when (err) {
                Constants.ERR_INVALID_APP_ID -> "Invalid Agora App ID."
                Constants.ERR_INVALID_TOKEN, Constants.ERR_TOKEN_EXPIRED ->
                    "Agora token rejected (code $err). Verify AGORA_APP_CERTIFICATE in Supabase Secrets."
                Constants.ERR_NOT_READY -> "Agora engine not ready (code $err)."
                else -> "Agora error (code $err)."
            }
            _state.update { it.copy(errorMessage = human) }
        }
    }

    private val secondaryHandler = object : IRtcEngineEventHandler() {
        override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
            Log.d(TAG, "Joined Rooms partner channel=$channel uid=$uid")
            _state.update { it.copy(secondaryJoined = true) }
        }

        override fun onUserJoined(uid: Int, elapsed: Int) {
            Log.d(TAG, "Rooms partner joined uid=$uid")
            _state.update { it.copy(secondaryRemoteUid = uid) }
        }

        override fun onFirstRemoteVideoDecoded(uid: Int, width: Int, height: Int, elapsed: Int) {
            Log.d(TAG, "Rooms partner first video uid=$uid ${width}x${height}")
            _state.update { it.copy(secondaryRemoteUid = uid) }
        }

        override fun onUserOffline(uid: Int, reason: Int) {
            Log.d(TAG, "Rooms partner offline uid=$uid")
            _state.update { cur ->
                if (cur.secondaryRemoteUid == uid) cur.copy(secondaryRemoteUid = 0) else cur
            }
        }

        override fun onError(err: Int) {
            Log.w(TAG, "Agora secondary error code=$err")
        }
    }

    fun ensureEngine(appId: String = AgoraChannelMath.AGORA_APP_ID): RtcEngineEx? {
        while (true) {
            val pendingRelease = engineReleaseLatch
            if (pendingRelease != null) {
                try {
                    if (!pendingRelease.await(15, TimeUnit.SECONDS)) return null
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            var retryAfterRelease = false
            val engine = synchronized(engineLifecycleLock) {
                if (engineReleaseLatch != null) {
                    retryAfterRelease = true
                    null
                } else {
                    rtcEngine?.let { return it }
                    val cleanAppId = appId.trim().ifEmpty { AgoraChannelMath.AGORA_APP_ID }
                    val ctxForAgora = safeAppContext
                    try {
                        val config = RtcEngineConfig()
                        config.mContext = ctxForAgora
                        config.mAppId = cleanAppId
                        config.mEventHandler = primaryHandler
                        config.mChannelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                        config.mAudioScenario = Constants.AUDIO_SCENARIO_CHATROOM

                        val created = RtcEngine.create(config)
                            ?: throw IllegalStateException("Agora RtcEngine.create returned null")
                        val newEngine = created as RtcEngineEx
                        newEngine.enableVideo()
                        newEngine.enableAudio()
                        newEngine.setAudioProfile(Constants.AUDIO_PROFILE_DEFAULT)
                        newEngine.setChannelProfile(Constants.CHANNEL_PROFILE_LIVE_BROADCASTING)
                        newEngine.setDefaultAudioRoutetoSpeakerphone(true)
                        newEngine.setEnableSpeakerphone(true)
                        newEngine.enableDualStreamMode(true)
                        newEngine.setRemoteDefaultVideoStreamType(Constants.VIDEO_STREAM_HIGH)
                        newEngine.setLocalPublishFallbackOption(Constants.STREAM_FALLBACK_OPTION_AUDIO_ONLY)
                        newEngine.setRemoteSubscribeFallbackOption(Constants.STREAM_FALLBACK_OPTION_AUDIO_ONLY)
                        newEngine.setVideoEncoderConfiguration(
                            VideoEncoderConfiguration(
                                VideoEncoderConfiguration.VD_840x480,
                                VideoEncoderConfiguration.FRAME_RATE.FRAME_RATE_FPS_24,
                                VideoEncoderConfiguration.STANDARD_BITRATE,
                                VideoEncoderConfiguration.ORIENTATION_MODE.ORIENTATION_MODE_FIXED_PORTRAIT
                            ).apply {
                                degradationPrefer = VideoEncoderConfiguration.DEGRADATION_PREFERENCE.MAINTAIN_BALANCED
                                mirrorMode = VideoEncoderConfiguration.MIRROR_MODE_TYPE.MIRROR_MODE_AUTO
                            }
                        )
                        rtcEngine = newEngine
                        _state.update { it.copy(engineReady = true, errorMessage = null) }
                        Log.d(TAG, "Native Agora RtcEngineEx created cleanly")
                        newEngine
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to initialize Agora RtcEngineEx", t)
                        _state.update {
                            it.copy(
                                engineReady = false,
                                errorMessage = "Camera engine failed to start: ${t.message ?: t.javaClass.simpleName}"
                            )
                        }
                        null
                    }
                }
            }
            if (retryAfterRelease) continue
            return engine
        }
    }

    fun startLocalPreview(frontCamera: Boolean = _state.value.isFrontCamera) {
        shouldRunLocalPreview = true
        val requestSeq = previewRequestSeq.incrementAndGet()
        mainHandler.post {
            if (requestSeq != previewRequestSeq.get() || !shouldRunLocalPreview) return@post
            val engine = ensureEngine() ?: return@post
            try {
                val camDir = if (frontCamera) {
                    CameraCapturerConfiguration.CAMERA_DIRECTION.CAMERA_FRONT
                } else {
                    CameraCapturerConfiguration.CAMERA_DIRECTION.CAMERA_REAR
                }
                engine.setCameraCapturerConfiguration(CameraCapturerConfiguration(camDir))
                engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
                engine.enableLocalVideo(!_state.value.isCameraMuted)
                engine.enableLocalAudio(true)
                _state.update {
                    it.copy(
                        isFrontCamera = frontCamera,
                        isBroadcaster = true,
                        errorMessage = null
                    )
                }
                boundLocalView?.let { view ->
                    attachLocalViewInternal(engine, view, frontCamera)
                }
                val rc = engine.startPreview()
                Log.d(TAG, "startPreview(front=$frontCamera) rc=$rc")
                if (rc != 0) {
                    _state.update { it.copy(errorMessage = "Camera preview returned code $rc. Tap Retry.") }
                } else {
                    _state.update { it.copy(previewActive = true) }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "startLocalPreview exception", t)
                _state.update { it.copy(errorMessage = "Could not open camera: ${t.message}") }
            }
        }
    }

    fun attachLocalVideoView(view: View) {
        boundLocalView = view
        mainHandler.post {
            val engine = ensureEngine() ?: return@post
            attachLocalViewInternal(engine, view, _state.value.isFrontCamera)
            if (shouldRunLocalPreview && !_state.value.isCameraMuted) {
                val rc = engine.startPreview()
                Log.d(TAG, "attachLocalVideoView -> startPreview rc=$rc")
                if (rc == 0) _state.update { it.copy(previewActive = true, errorMessage = null) }
            }
        }
    }

    private fun attachLocalViewInternal(engine: RtcEngineEx, view: View, isFront: Boolean) {
        val mirror = if (isFront) {
            Constants.VIDEO_MIRROR_MODE_ENABLED
        } else {
            Constants.VIDEO_MIRROR_MODE_DISABLED
        }
        val rc = engine.setupLocalVideo(VideoCanvas(view, Constants.RENDER_MODE_HIDDEN, 0, mirror))
        Log.d(TAG, "setupLocalVideo(${view.javaClass.simpleName}) rc=$rc")
    }

    fun attachRemotePrimaryView(uid: Int, view: View) {
        if (uid == 0) return
        mainHandler.post {
            val engine = rtcEngine ?: return@post
            val rc = engine.setupRemoteVideo(VideoCanvas(view, Constants.RENDER_MODE_HIDDEN, uid))
            Log.d(TAG, "setupRemoteVideo(uid=$uid) rc=$rc")
        }
    }

    fun attachRemoteSecondaryView(uid: Int, view: View) {
        if (uid == 0) return
        mainHandler.post {
            val engine = rtcEngine ?: return@post
            val conn = secondaryConnection ?: return@post
            val rc = engine.setupRemoteVideoEx(VideoCanvas(view, Constants.RENDER_MODE_HIDDEN, uid), conn)
            Log.d(TAG, "setupRemoteVideoEx(uid=$uid) rc=$rc")
        }
    }

    fun joinPrimaryChannel(
        appId: String,
        token: String,
        channelName: String,
        uid: Int,
        isBroadcaster: Boolean,
        forceRejoin: Boolean = false
    ) {
        shouldRunLocalPreview = isBroadcaster
        val requestSeq = primaryRequestSeq.incrementAndGet()
        mainHandler.post {
            if (requestSeq != primaryRequestSeq.get()) return@post
            val engine = ensureEngine(appId) ?: return@post
            val cleanChannel = channelName.trim()
            if (cleanChannel.isEmpty()) return@post
            try {
                val currentChannel = _state.value.channelName
                if (forceRejoin || (currentChannel.isNotBlank() && currentChannel != cleanChannel)) {
                    try { engine.leaveChannel() } catch (_: Exception) {}
                }
                val cur = _state.value
                _state.update {
                    it.copy(
                        channelJoined = false,
                        remotePrimaryUids = emptySet(),
                        channelName = cleanChannel,
                        localUid = uid,
                        isBroadcaster = isBroadcaster,
                        connectionStateText = "Loading...",
                        errorMessage = null
                    )
                }
                val options = ChannelMediaOptions().apply {
                    channelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                    clientRoleType = if (isBroadcaster) {
                        Constants.CLIENT_ROLE_BROADCASTER
                    } else {
                        Constants.CLIENT_ROLE_AUDIENCE
                    }
                    audienceLatencyLevel = Constants.AUDIENCE_LATENCY_LEVEL_ULTRA_LOW_LATENCY
                    publishCameraTrack = isBroadcaster && !cur.isCameraMuted
                    publishMicrophoneTrack = isBroadcaster && !cur.isMicMuted
                    autoSubscribeAudio = true
                    autoSubscribeVideo = true
                }
                if (isBroadcaster) {
                    engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
                    engine.enableLocalVideo(!cur.isCameraMuted)
                    engine.enableLocalAudio(true)
                    engine.muteLocalAudioStream(cur.isMicMuted)
                    engine.muteLocalVideoStream(cur.isCameraMuted)
                    boundLocalView?.let { attachLocalViewInternal(engine, it, cur.isFrontCamera) }
                    engine.startPreview()
                } else {
                    engine.setClientRole(Constants.CLIENT_ROLE_AUDIENCE)
                    engine.muteAllRemoteAudioStreams(cur.isRemoteAudioMuted)
                }

                val rc = engine.joinChannel(token.ifBlank { null }, cleanChannel, uid, options)
                Log.d(TAG, "joinChannel($cleanChannel, uid=$uid, host=$isBroadcaster) rc=$rc")
                if (rc != 0) {
                    _state.update {
                        it.copy(
                            channelJoined = false,
                            connectionStateText = "Join failed ($rc)",
                            errorMessage = "Could not join live room (code $rc)."
                        )
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "joinPrimaryChannel error", t)
                _state.update { it.copy(errorMessage = "Join failed: ${t.message}") }
            }
        }
    }

    fun joinSecondaryChannel(
        appId: String,
        token: String,
        channelName: String,
        uid: Int,
        shouldJoin: () -> Boolean = { true }
    ) {
        val requestSeq = secondaryRequestSeq.incrementAndGet()
        mainHandler.post {
            if (requestSeq != secondaryRequestSeq.get() || !shouldJoin()) return@post
            val engine = ensureEngine(appId) ?: return@post
            leaveSecondaryInternal(engine)
            val clean = channelName.trim()
            if (clean.isEmpty()) return@post
            try {
                val conn = RtcConnection(clean, uid)
                secondaryConnection = conn
                val options = ChannelMediaOptions().apply {
                    channelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                    clientRoleType = Constants.CLIENT_ROLE_AUDIENCE
                    audienceLatencyLevel = Constants.AUDIENCE_LATENCY_LEVEL_ULTRA_LOW_LATENCY
                    publishCameraTrack = false
                    publishMicrophoneTrack = false
                    autoSubscribeAudio = true
                    autoSubscribeVideo = true
                }
                val rc = engine.joinChannelEx(token.ifBlank { null }, conn, options, secondaryHandler)
                Log.d(TAG, "joinChannelEx($clean, uid=$uid) rc=$rc")
                if (rc != 0) {
                    _state.update {
                        it.copy(secondaryJoined = false, secondaryRemoteUid = 0, errorMessage = "Could not join Rooms partner (code $rc).")
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "joinSecondaryChannel error", t)
            }
        }
    }

    fun leavePrimaryChannel() {
        primaryRequestSeq.incrementAndGet()
        mainHandler.post {
            try {
                rtcEngine?.leaveChannel()
            } catch (_: Exception) {}
            _state.update {
                it.copy(
                    channelJoined = false,
                    channelName = "",
                    remotePrimaryUids = emptySet(),
                    connectionStateText = "Ended",
                    errorMessage = null
                )
            }
        }
    }

    fun leaveSecondaryChannel() {
        secondaryRequestSeq.incrementAndGet()
        mainHandler.post {
            rtcEngine?.let { leaveSecondaryInternal(it) }
        }
    }

    private fun leaveSecondaryInternal(engine: RtcEngineEx) {
        val conn = secondaryConnection
        if (conn != null) {
            try { engine.leaveChannelEx(conn) } catch (_: Exception) {}
            secondaryConnection = null
        }
        _state.update { it.copy(secondaryJoined = false, secondaryRemoteUid = 0) }
    }

    fun switchRole(
        isBroadcaster: Boolean,
        newToken: String?,
        enableCamera: Boolean,
        enableMic: Boolean,
        shouldApply: () -> Boolean = { true },
        onResult: ((Boolean) -> Unit)? = null
    ) {
        mainHandler.post {
            if (!shouldApply()) {
                onResult?.invoke(false)
                return@post
            }
            val engine = rtcEngine ?: run {
                onResult?.invoke(false)
                return@post
            }
            shouldRunLocalPreview = isBroadcaster && enableCamera
            try {
                if (!newToken.isNullOrBlank()) {
                    engine.renewToken(newToken)
                }
                val options = ChannelMediaOptions().apply {
                    channelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                    clientRoleType = if (isBroadcaster) {
                        Constants.CLIENT_ROLE_BROADCASTER
                    } else {
                        Constants.CLIENT_ROLE_AUDIENCE
                    }
                    audienceLatencyLevel = Constants.AUDIENCE_LATENCY_LEVEL_ULTRA_LOW_LATENCY
                    publishCameraTrack = isBroadcaster && enableCamera
                    publishMicrophoneTrack = isBroadcaster && enableMic
                    autoSubscribeAudio = true
                    autoSubscribeVideo = true
                }
                val result = engine.updateChannelMediaOptions(options)
                if (result != 0) {
                    shouldRunLocalPreview = _state.value.isBroadcaster && !_state.value.isCameraMuted
                    _state.update { it.copy(errorMessage = "Could not change live stage role (code $result).") }
                    onResult?.invoke(false)
                    return@post
                }
                if (isBroadcaster) {
                    engine.enableLocalAudio(true)
                    engine.muteLocalAudioStream(!enableMic)
                    engine.enableLocalVideo(enableCamera)
                    engine.muteLocalVideoStream(!enableCamera)
                    if (enableCamera) {
                        boundLocalView?.let { attachLocalViewInternal(engine, it, _state.value.isFrontCamera) }
                        engine.startPreview()
                    }
                } else {
                    engine.stopPreview()
                    engine.enableLocalVideo(false)
                    engine.enableLocalAudio(false)
                }
                _state.update {
                    it.copy(
                        isBroadcaster = isBroadcaster,
                        isCameraMuted = !enableCamera,
                        isMicMuted = !enableMic
                    )
                }
                onResult?.invoke(true)
            } catch (t: Throwable) {
                Log.e(TAG, "switchRole error", t)
                shouldRunLocalPreview = _state.value.isBroadcaster && !_state.value.isCameraMuted
                onResult?.invoke(false)
            }
        }
    }

    fun renewPrimaryToken(token: String, expectedChannelName: String? = null) {
        if (token.isBlank()) return
        mainHandler.post {
            if (!expectedChannelName.isNullOrBlank() && _state.value.channelName != expectedChannelName) return@post
            try { rtcEngine?.renewToken(token) } catch (_: Exception) {}
        }
    }

    fun flipCamera() {
        mainHandler.post {
            val engine = rtcEngine ?: return@post
            try {
                val rc = engine.switchCamera()
                if (rc == 0) {
                    val nowFront = !_state.value.isFrontCamera
                    val mirror = if (nowFront) {
                        Constants.VIDEO_MIRROR_MODE_ENABLED
                    } else {
                        Constants.VIDEO_MIRROR_MODE_DISABLED
                    }
                    engine.setLocalRenderMode(Constants.RENDER_MODE_HIDDEN, mirror)
                    _state.update {
                        it.copy(
                            isFrontCamera = nowFront,
                            isTorchOn = if (nowFront) false else it.isTorchOn
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "flipCamera notice: ${e.message}")
            }
        }
    }

    fun setMicMuted(muted: Boolean) {
        mainHandler.post {
            try {
                rtcEngine?.muteLocalAudioStream(muted)
                _state.update { it.copy(isMicMuted = muted) }
            } catch (_: Exception) {}
        }
    }

    fun setCameraMuted(muted: Boolean) {
        mainHandler.post {
            try {
                val engine = rtcEngine
                engine?.muteLocalVideoStream(muted)
                engine?.enableLocalVideo(!muted)
                if (!muted) {
                    boundLocalView?.let { v -> engine?.let { attachLocalViewInternal(it, v, _state.value.isFrontCamera) } }
                    engine?.startPreview()
                }
                _state.update { it.copy(isCameraMuted = muted) }
            } catch (_: Exception) {}
        }
    }

    fun setTorchEnabled(enabled: Boolean) {
        mainHandler.post {
            try {
                val engine = rtcEngine ?: return@post
                if (!_state.value.isFrontCamera && engine.isCameraTorchSupported) {
                    engine.setCameraTorchOn(enabled)
                    _state.update { it.copy(isTorchOn = enabled) }
                }
            } catch (_: Exception) {}
        }
    }

    fun setRemoteAudioMuted(muted: Boolean) {
        mainHandler.post {
            try {
                val engine = rtcEngine
                engine?.muteAllRemoteAudioStreams(muted)
                secondaryConnection?.let { conn ->
                    engine?.muteAllRemoteAudioStreamsEx(muted, conn)
                }
                _state.update { it.copy(isRemoteAudioMuted = muted) }
            } catch (_: Exception) {}
        }
    }

    fun release() {
        previewRequestSeq.incrementAndGet()
        primaryRequestSeq.incrementAndGet()
        secondaryRequestSeq.incrementAndGet()
        shouldRunLocalPreview = false
        boundLocalView = null
        val releaseLatch = CountDownLatch(1)
        val engine = synchronized(engineLifecycleLock) {
            val current = rtcEngine
            rtcEngine = null
            if (current != null) engineReleaseLatch = releaseLatch
            current
        }
        if (engine != null) {
            try { leaveSecondaryInternal(engine) } catch (_: Exception) {}
            try { engine.stopPreview() } catch (_: Exception) {}
            try { engine.leaveChannel() } catch (_: Exception) {}
            bgExecutor.execute {
                try {
                    RtcEngine.destroy()
                } catch (_: Exception) {
                } finally {
                    synchronized(engineLifecycleLock) {
                        if (engineReleaseLatch === releaseLatch) engineReleaseLatch = null
                    }
                    releaseLatch.countDown()
                }
            }
        }
        _state.value = AgoraStatusState()
    }

    companion object {
        private const val TAG = "BanterNativeAgora"
        private val engineLifecycleLock = Any()
        @Volatile
        private var engineReleaseLatch: CountDownLatch? = null

        /**
         * Creates a hardware SurfaceView that notifies [onReady] strictly AFTER its Surface exists.
         */
        fun createBoundSurfaceView(context: Context, onReady: (SurfaceView) -> Unit): SurfaceView {
            val sv = SurfaceView(context)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    onReady(sv)
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (width > 0 && height > 0) onReady(sv)
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {}
            })
            return sv
        }

        /**
         * Creates a rounded TextureView that notifies [onReady] strictly AFTER SurfaceTexture is ready.
         */
        fun createBoundTextureView(
            context: Context,
            cornerRadiusPx: Float,
            onReady: (TextureView) -> Unit
        ): TextureView {
            val tv = TextureView(context)
            tv.isOpaque = true
            if (Build.VERSION.SDK_INT >= 21 && cornerRadiusPx > 0.5f) {
                tv.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                    }
                }
                tv.clipToOutline = true
            }
            tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    onReady(tv)
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
            if (tv.isAvailable) {
                onReady(tv)
            }
            return tv
        }
    }
}
