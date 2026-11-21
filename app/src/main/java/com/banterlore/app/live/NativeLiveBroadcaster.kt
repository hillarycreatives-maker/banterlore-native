package com.banterlore.app.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.util.Size
import android.view.PixelCopy
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.banterlore.app.camera.CameraClarityProfile
import com.banterlore.app.camera.FrontClarityCameraEffect
import com.banterlore.app.camera.FrontClaritySurfaceProcessor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Hardware-accelerated native Camera2 + WebRTC broadcaster for BanterLore Go Live.
 * Renders directly to a SurfaceViewRenderer behind the transparent WebView overlay
 * and publishes via both SRS WHIP and P2P viewer handshakes.
 */
class NativeLiveBroadcaster(
    private val context: Context,
    private val onP2PSignal: (JSONObject) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var localAudioTrack: AudioTrack? = null
    private var renderer: SurfaceViewRenderer? = null
    private var rendererInitialized = false

    // Shared CameraX + FrontClarityGlEffect pipeline (same perfected camera system as CameraEngine)
    private var liveCameraProvider: ProcessCameraProvider? = null
    private var liveCamera: Camera? = null
    private var liveClarityEffect: FrontClarityCameraEffect? = null
    private var liveInputSurface: Surface? = null
    private var usingCameraXPipeline = false

    private var isFrontCamera = true
    private var isFrontClarityEnabled = true
    private var isTorchOn = false
    private var currentZoomPreset = 0 // 0x wide unzoomed default
    private var isAudioMuted = false
    private var isVideoMuted = false
    private var isPreviewActive = false

    // Real-time live snapshot capture (zero overhead when idle)
    private val snapshotExecutor = Executors.newSingleThreadExecutor()
    private val pendingSnapshotCallback = AtomicReference<((String?, Int, Int) -> Unit)?>(null)
    private val snapshotSink = VideoSink { frame ->
        val cb = pendingSnapshotCallback.getAndSet(null) ?: return@VideoSink
        try {
            frame.retain()
            val mirror = isFrontCamera
            snapshotExecutor.execute {
                try {
                    val result = encodeFrameToJpegDataUri(frame, mirror)
                    mainHandler.post { cb(result?.first, result?.second ?: 0, result?.third ?: 0) }
                } catch (e: Throwable) {
                    Log.w(TAG, "Live snapshot encode error: ${e.message}")
                    mainHandler.post { cb(null, 0, 0) }
                } finally {
                    try { frame.release() } catch (_: Exception) {}
                }
            }
        } catch (e: Throwable) {
            mainHandler.post { cb(null, 0, 0) }
        }
    }

    // WHIP Session
    private var whipPeerConnection: PeerConnection? = null
    private var whipResourceUrl: String? = null

    // P2P Viewers
    private val viewerPeers = ConcurrentHashMap<String, PeerConnection>()
    private val pendingIce = ConcurrentHashMap<String, MutableList<IceCandidate>>()
    private var activeStreamId: String = ""
    private var activeHostUserId: String = ""

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun3.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun4.l.google.com:19302").createIceServer()
    )

    @Synchronized
    private fun ensureFactory(): EglBase.Context {
        val existingEgl = eglBase
        if (existingEgl != null && factory != null) {
            return existingEgl.eglBaseContext
        }

        val initOptions = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(initOptions)

        val egl = EglBase.create()
        eglBase = egl
        val eglCtx = egl.eglBaseContext

        val encoderFactory = DefaultVideoEncoderFactory(eglCtx, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglCtx)

        val builder = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)

        try {
            val adm = JavaAudioDeviceModule.builder(context.applicationContext)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .createAudioDeviceModule()
            audioDeviceModule = adm
            builder.setAudioDeviceModule(adm)
        } catch (e: Exception) {
            Log.w(TAG, "Hardware AudioDeviceModule fallback: ${e.message}")
        }

        factory = builder.createPeerConnectionFactory()
        return eglCtx
    }

    fun startPreview(targetRenderer: SurfaceViewRenderer, facing: String) {
        mainHandler.post {
            try {
                val wantFront = !facing.equals("environment", ignoreCase = true)
                if (isPreviewActive && renderer === targetRenderer && (usingCameraXPipeline || videoCapturer != null)) {
                    if (isFrontCamera != wantFront) {
                        flipCamera(null)
                    }
                    return@post
                }

                stopInternal()
                val eglCtx = ensureFactory()
                renderer = targetRenderer
                if (!rendererInitialized) {
                    targetRenderer.init(eglCtx, null)
                    rendererInitialized = true
                }
                targetRenderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                targetRenderer.setEnableHardwareScaler(true)
                try { targetRenderer.disableFpsReduction() } catch (_: Exception) {}
                isFrontCamera = wantFront
                currentZoomPreset = 0
                targetRenderer.setMirror(isFrontCamera)

                val pcf = factory ?: return@post
                val vSource = pcf.createVideoSource(false)
                videoSource = vSource

                val stHelper = SurfaceTextureHelper.create("BanterLoreLiveCap", eglCtx)
                surfaceTextureHelper = stHelper

                val vTrack = pcf.createVideoTrack("BL_LIVE_VIDEO", vSource).apply {
                    setEnabled(!isVideoMuted)
                    addSink(targetRenderer)
                }
                localVideoTrack = vTrack

                val audioConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                }
                val aSource = pcf.createAudioSource(audioConstraints)
                audioSource = aSource
                val aTrack = pcf.createAudioTrack("BL_LIVE_AUDIO", aSource).apply {
                    setEnabled(!isAudioMuted)
                }
                localAudioTrack = aTrack
                isPreviewActive = true

                // Direct zero-copy CameraX Preview -> SurfaceTextureHelper pipeline (no double-EGL stall)
                // with CameraClarityProfile FAST ISP + 24-30fps lock + front indoor exposure lift.
                if (context is LifecycleOwner && !CameraClarityProfile.isRunningOnEmulator()) {
                    startCameraXLivePipeline(context, stHelper, vSource, wantFront)
                } else {
                    startFallbackCamera2Capturer(stHelper, vSource, wantFront)
                }
            } catch (e: Exception) {
                Log.e(TAG, "startPreview error", e)
            }
        }
    }

    private fun startCameraXLivePipeline(
        lifecycleOwner: LifecycleOwner,
        stHelper: SurfaceTextureHelper,
        vSource: VideoSource,
        wantFront: Boolean
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!isPreviewActive || surfaceTextureHelper !== stHelper) return@addListener
            try {
                val provider = future.get()
                liveCameraProvider = provider
                bindCameraXLiveUseCase(provider, lifecycleOwner, stHelper, vSource, wantFront)
            } catch (t: Throwable) {
                Log.w(TAG, "CameraX live init failed, falling back to Camera2Enumerator: ${t.message}")
                startFallbackCamera2Capturer(stHelper, vSource, wantFront)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCameraXLiveUseCase(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        stHelper: SurfaceTextureHelper,
        vSource: VideoSource,
        wantFront: Boolean
    ) {
        try {
            unbindCameraXLiveOnly()
            stHelper.stopListening()

            val targetLens = if (wantFront) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            val resolvedLens = when {
                hasLens(provider, targetLens) -> targetLens
                hasLens(provider, CameraSelector.LENS_FACING_BACK) -> CameraSelector.LENS_FACING_BACK
                else -> CameraSelector.LENS_FACING_FRONT
            }
            isFrontCamera = resolvedLens == CameraSelector.LENS_FACING_FRONT
            renderer?.setMirror(isFrontCamera)

            val selector = CameraSelector.Builder().requireLensFacing(resolvedLens).build()

            // Crisp 720p-1080p 16:9 livestream capture (smooth 30fps, low latency WHIP/P2P)
            val resSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(720, 1280),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(resSelector)
                .setTargetRotation(Surface.ROTATION_0)

            // Apply the EXACT SAME zero-stutter FAST ISP + antibanding + face-priority + 24-30fps tuning as CameraEngine
            CameraClarityProfile.applyCamera2ClarityOptions(
                context = context,
                extender = Camera2Interop.Extender(previewBuilder),
                lensFacing = resolvedLens,
                forVideo = true,
                forStillPhoto = false
            )

            // Resolve exact hardware sensor orientation upfront before SurfaceProvider fires
            val resolvedSensorRotation = run {
                try {
                    val camId = CameraClarityProfile.findCameraId(context, isFrontCamera)
                    val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
                    val deg = if (camId != null && mgr != null) {
                        mgr.getCameraCharacteristics(camId)
                            .get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION)
                    } else null
                    deg ?: if (isFrontCamera) 270 else 90
                } catch (_: Throwable) {
                    if (isFrontCamera) 270 else 90
                }
            }

            val preview = previewBuilder.build()
            preview.setSurfaceProvider(ContextCompat.getMainExecutor(context)) { request ->
                try {
                    val res = request.resolution
                    stHelper.setTextureSize(res.width.coerceAtLeast(1), res.height.coerceAtLeast(1))
                    val frameRotation = liveCamera?.cameraInfo?.sensorRotationDegrees ?: resolvedSensorRotation
                    stHelper.setFrameRotation(frameRotation)

                    val surface = Surface(stHelper.surfaceTexture)
                    liveInputSurface = surface
                    request.provideSurface(surface, ContextCompat.getMainExecutor(context)) {
                        try { surface.release() } catch (_: Exception) {}
                        if (liveInputSurface === surface) liveInputSurface = null
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Live SurfaceProvider error: ${e.message}")
                    request.willNotProvideSurface()
                }
            }

            stHelper.startListening { frame ->
                try {
                    vSource.capturerObserver.onFrameCaptured(frame)
                } catch (_: Exception) {}
            }
            vSource.capturerObserver.onCapturerStarted(true)

            // Direct CameraX Preview -> WebRTC SurfaceTextureHelper (zero intermediate EGL shader hop
            // prevents BufferQueue backpressure stalls & mid-stream freezes during motion).
            val boundCam = provider.bindToLifecycle(lifecycleOwner, selector, preview)
            liveCamera = boundCam
            usingCameraXPipeline = true

            // Preserve 0x wide default framing + automatic front indoor brightness boost + torch state
            applyLiveZoomPresetInternal(currentZoomPreset)
            CameraClarityProfile.applyExposureTuning(boundCam.cameraControl, boundCam.cameraInfo, isFrontCamera)
            if (boundCam.cameraInfo.hasFlashUnit()) {
                boundCam.cameraControl.enableTorch(isTorchOn && !isFrontCamera)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "CameraX live bind failed, switching to Camera2 fallback: ${t.message}")
            unbindCameraXLiveOnly()
            startFallbackCamera2Capturer(stHelper, vSource, wantFront)
        }
    }

    private fun startFallbackCamera2Capturer(
        stHelper: SurfaceTextureHelper,
        vSource: VideoSource,
        wantFront: Boolean
    ) {
        try {
            usingCameraXPipeline = false
            val capturer = createCamera2Capturer(wantFront)
            if (capturer == null) {
                Log.e(TAG, "No Camera2 device available")
                return
            }
            videoCapturer = capturer
            capturer.initialize(stHelper, context.applicationContext, vSource.capturerObserver)
            if (CameraClarityProfile.isRunningOnEmulator()) {
                capturer.startCapture(640, 480, 30)
            } else {
                capturer.startCapture(720, 1280, 30)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallback Camera2 capturer error", e)
        }
    }

    private fun hasLens(provider: ProcessCameraProvider, lensFacing: Int): Boolean {
        return try {
            provider.hasCamera(CameraSelector.Builder().requireLensFacing(lensFacing).build())
        } catch (_: Exception) {
            false
        }
    }

    private fun releaseLiveClarityEffect() {
        try { liveClarityEffect?.release() } catch (_: Exception) {}
        liveClarityEffect = null
    }

    private fun unbindCameraXLiveOnly() {
        releaseLiveClarityEffect()
        try { liveCameraProvider?.unbindAll() } catch (_: Exception) {}
        liveCamera = null
        try { liveInputSurface?.release() } catch (_: Exception) {}
        liveInputSurface = null
        usingCameraXPipeline = false
    }

    private fun createCamera2Capturer(preferFront: Boolean): CameraVideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        val devices = enumerator.deviceNames
        for (name in devices) {
            if (preferFront && enumerator.isFrontFacing(name)) {
                return enumerator.createCapturer(name, null)
            }
            if (!preferFront && enumerator.isBackFacing(name)) {
                return enumerator.createCapturer(name, null)
            }
        }
        for (name in devices) {
            enumerator.createCapturer(name, null)?.let { return it }
        }
        return null
    }

    fun flipCamera(onComplete: ((Boolean) -> Unit)?) {
        if (usingCameraXPipeline && context is LifecycleOwner) {
            mainHandler.post {
                val provider = liveCameraProvider
                val stHelper = surfaceTextureHelper
                val vSource = videoSource
                if (provider != null && stHelper != null && vSource != null) {
                    val nextFront = !isFrontCamera
                    currentZoomPreset = 0
                    bindCameraXLiveUseCase(provider, context, stHelper, vSource, nextFront)
                    onComplete?.invoke(isFrontCamera)
                } else {
                    onComplete?.invoke(isFrontCamera)
                }
            }
            return
        }

        val cap = videoCapturer ?: run {
            onComplete?.invoke(isFrontCamera)
            return
        }
        cap.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(nowFront: Boolean) {
                isFrontCamera = nowFront
                mainHandler.post {
                    renderer?.setMirror(nowFront)
                    onComplete?.invoke(nowFront)
                }
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                Log.w(TAG, "switchCamera error: $errorDescription")
                mainHandler.post { onComplete?.invoke(isFrontCamera) }
            }
        })
    }

    fun setTorchEnabled(enabled: Boolean) {
        isTorchOn = enabled
        mainHandler.post {
            try {
                val cam = liveCamera ?: return@post
                if (cam.cameraInfo.hasFlashUnit()) {
                    cam.cameraControl.enableTorch(enabled)
                }
            } catch (_: Exception) {}
        }
    }

    fun setZoomPreset(preset: Int) {
        currentZoomPreset = preset
        mainHandler.post { applyLiveZoomPresetInternal(preset) }
    }

    private fun applyLiveZoomPresetInternal(preset: Int) {
        val cam = liveCamera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        try {
            if (preset <= 0) {
                cam.cameraControl.setLinearZoom(0f)
                cam.cameraControl.setZoomRatio(state.minZoomRatio)
            } else {
                val target = when (preset) {
                    1 -> if (state.minZoomRatio < 0.95f) 1.0f else (state.minZoomRatio * 1.25f)
                    2 -> 2.0f
                    4 -> 4.0f
                    else -> preset.toFloat()
                }.coerceIn(state.minZoomRatio, state.maxZoomRatio)
                cam.cameraControl.setZoomRatio(target)
            }
        } catch (_: Exception) {}
    }

    fun setFrontClarityEnabled(enabled: Boolean) {
        isFrontClarityEnabled = enabled
        liveClarityEffect?.setClarityEnabled(enabled && isFrontCamera)
    }

    fun setAudioMuted(muted: Boolean) {
        isAudioMuted = muted
        try {
            localAudioTrack?.setEnabled(!muted)
        } catch (_: Exception) {}
    }

    fun setVideoMuted(muted: Boolean) {
        isVideoMuted = muted
        try {
            localVideoTrack?.setEnabled(!muted)
        } catch (_: Exception) {}
    }

    fun configureSessionIds(streamId: String, hostUserId: String) {
        activeStreamId = streamId
        activeHostUserId = hostUserId
    }

    fun startWhipBroadcast(
        primaryWhipUrl: String,
        fallbackWhipUrl: String?,
        onResult: (Boolean, String?) -> Unit
    ) {
        Thread {
            try {
                closeWhip()
                val deadline = System.currentTimeMillis() + 2500L
                while ((factory == null || localVideoTrack == null || localAudioTrack == null) && System.currentTimeMillis() < deadline) {
                    try { Thread.sleep(50L) } catch (_: InterruptedException) { break }
                }
                val pcf = factory ?: throw IllegalStateException("Camera factory not initialized")
                val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
                    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                }

                val iceLatch = CountDownLatch(1)
                val pc = pcf.createPeerConnection(rtcConfig, object : EmptyPeerObserver() {
                    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                        if (state == PeerConnection.IceGatheringState.COMPLETE) {
                            iceLatch.countDown()
                        }
                    }
                }) ?: throw IllegalStateException("Could not create WHIP PeerConnection")

                whipPeerConnection = pc
                val streamIds = listOf("banterlore_whip")
                localVideoTrack?.let { vt ->
                    val init = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streamIds)
                    val transceiver = pc.addTransceiver(vt, init)
                    applyLowBandwidthVideoParams(transceiver.sender, isWhip = true)
                }
                localAudioTrack?.let { at ->
                    val init = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streamIds)
                    val transceiver = pc.addTransceiver(at, init)
                    applyLowBandwidthAudioParams(transceiver.sender)
                }

                val offer = createOfferBlocking(pc)
                    ?: throw IllegalStateException("Failed to create WHIP SDP offer")
                setLocalDescriptionBlocking(pc, offer)
                iceLatch.await(1500, TimeUnit.MILLISECONDS)

                val finalOfferSdp = pc.localDescription?.description ?: offer.description
                val sdpBody = finalOfferSdp.toRequestBody("application/sdp".toMediaType())

                var responseUrl = primaryWhipUrl
                var answerSdp: String? = null
                var locationHeader: String? = null

                fun tryPost(url: String): Boolean {
                    val req = Request.Builder()
                        .url(url)
                        .post(sdpBody)
                        .header("Content-Type", "application/sdp")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bodyStr = resp.body?.string() ?: ""
                            if (bodyStr.trim().startsWith("v=")) {
                                answerSdp = bodyStr
                                locationHeader = resp.header("Location")
                                responseUrl = url
                                return true
                            }
                        }
                        return false
                    }
                }

                var published = false
                try {
                    published = tryPost(primaryWhipUrl)
                } catch (e: Exception) {
                    Log.w(TAG, "Primary WHIP failed: ${e.message}")
                }
                if (!published && !fallbackWhipUrl.isNullOrBlank()) {
                    try {
                        published = tryPost(fallbackWhipUrl)
                    } catch (e: Exception) {
                        Log.w(TAG, "Fallback WHIP failed: ${e.message}")
                    }
                }

                val finalAnswer = answerSdp
                if (!published || finalAnswer.isNullOrBlank()) {
                    closeWhip()
                    onResult(false, "WHIP endpoint rejected broadcast")
                    return@Thread
                }

                whipResourceUrl = locationHeader?.let { loc ->
                    if (loc.startsWith("http")) loc else java.net.URL(java.net.URL(responseUrl), loc).toString()
                }
                setRemoteDescriptionBlocking(pc, SessionDescription(SessionDescription.Type.ANSWER, finalAnswer))
                Log.d(TAG, "Native WHIP live broadcast active!")
                onResult(true, null)
            } catch (e: Exception) {
                Log.e(TAG, "startWhipBroadcast error", e)
                closeWhip()
                onResult(false, e.message)
            }
        }.start()
    }

    fun handleViewerRequestVideo(viewerId: String) {
        if (viewerId.isBlank() || factory == null) return
        Thread {
            try {
                val existing = viewerPeers[viewerId]
                if (existing != null) {
                    val st = existing.connectionState()
                    if (st == PeerConnection.PeerConnectionState.CONNECTED || st == PeerConnection.PeerConnectionState.CONNECTING) {
                        return@Thread
                    }
                    closeViewerPeer(viewerId)
                }

                val pcf = factory ?: return@Thread
                val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
                    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                    iceCandidatePoolSize = 4
                }

                val pc = pcf.createPeerConnection(rtcConfig, object : EmptyPeerObserver() {
                    override fun onIceCandidate(candidate: IceCandidate?) {
                        if (candidate == null) return
                        try {
                            val candObj = JSONObject().apply {
                                put("candidate", candidate.sdp)
                                put("sdpMid", candidate.sdpMid)
                                put("sdpMLineIndex", candidate.sdpMLineIndex)
                            }
                            onP2PSignal(JSONObject().apply {
                                put("event", "webrtc_ice")
                                put("payload", JSONObject().apply {
                                    put("targetId", viewerId)
                                    put("fromId", activeHostUserId)
                                    put("candidate", candObj)
                                })
                            })
                        } catch (_: Exception) {}
                    }

                    override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                        if (newState == PeerConnection.PeerConnectionState.FAILED ||
                            newState == PeerConnection.PeerConnectionState.CLOSED
                        ) {
                            closeViewerPeer(viewerId)
                        }
                    }
                }) ?: return@Thread

                viewerPeers[viewerId] = pc
                val streamIds = listOf("banterlore_p2p")
                localVideoTrack?.let { vt ->
                    val sender = pc.addTrack(vt, streamIds)
                    applyLowBandwidthVideoParams(sender, isWhip = false)
                }
                localAudioTrack?.let { at ->
                    val sender = pc.addTrack(at, streamIds)
                    applyLowBandwidthAudioParams(sender)
                }

                val offerConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
                }
                val offer = createOfferBlocking(pc, offerConstraints) ?: run {
                    closeViewerPeer(viewerId)
                    return@Thread
                }
                setLocalDescriptionBlocking(pc, offer)

                onP2PSignal(JSONObject().apply {
                    put("event", "webrtc_offer")
                    put("payload", JSONObject().apply {
                        put("targetViewerId", viewerId)
                        put("fromHostId", activeHostUserId)
                        put("streamId", activeStreamId)
                        put("offer", JSONObject().apply {
                            put("type", "offer")
                            put("sdp", pc.localDescription?.description ?: offer.description)
                        })
                    })
                })
            } catch (e: Exception) {
                Log.e(TAG, "handleViewerRequestVideo error for $viewerId", e)
                closeViewerPeer(viewerId)
            }
        }.start()
    }

    fun handleViewerAnswer(viewerId: String, sdpType: String, sdp: String) {
        val pc = viewerPeers[viewerId] ?: return
        Thread {
            try {
                val type = if (sdpType.equals("offer", ignoreCase = true)) {
                    SessionDescription.Type.OFFER
                } else {
                    SessionDescription.Type.ANSWER
                }
                setRemoteDescriptionBlocking(pc, SessionDescription(type, sdp))
                val queued = pendingIce.remove(viewerId)
                queued?.forEach { cand ->
                    try { pc.addIceCandidate(cand) } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "handleViewerAnswer error for $viewerId: ${e.message}")
            }
        }.start()
    }

    fun handleViewerIce(viewerId: String, sdpMid: String, sdpMLineIndex: Int, candidateSdp: String) {
        val pc = viewerPeers[viewerId] ?: return
        val ice = IceCandidate(sdpMid, sdpMLineIndex, candidateSdp)
        if (pc.remoteDescription != null) {
            try {
                pc.addIceCandidate(ice)
            } catch (_: Exception) {}
        } else {
            pendingIce.getOrPut(viewerId) { mutableListOf() }.add(ice)
        }
    }

    fun closeViewerPeer(viewerId: String) {
        pendingIce.remove(viewerId)
        viewerPeers.remove(viewerId)?.let { pc ->
            try { pc.close() } catch (_: Exception) {}
        }
    }

    private fun closeWhip() {
        val delUrl = whipResourceUrl
        whipResourceUrl = null
        if (!delUrl.isNullOrBlank()) {
            Thread {
                try {
                    val req = Request.Builder().url(delUrl).delete().build()
                    httpClient.newCall(req).execute().close()
                } catch (_: Exception) {}
            }.start()
        }
        whipPeerConnection?.let { pc ->
            try { pc.close() } catch (_: Exception) {}
        }
        whipPeerConnection = null
    }

    fun stopAll() {
        mainHandler.post {
            stopInternal()
        }
    }

    private fun stopInternal() {
        isPreviewActive = false
        closeWhip()
        viewerPeers.keys.toList().forEach { closeViewerPeer(it) }
        viewerPeers.clear()
        pendingIce.clear()

        pendingSnapshotCallback.set(null)
        try {
            renderer?.let { r -> localVideoTrack?.removeSink(r) }
            localVideoTrack?.removeSink(snapshotSink)
        } catch (_: Exception) {}
        try {
            surfaceTextureHelper?.stopListening()
        } catch (_: Exception) {}
        unbindCameraXLiveOnly()
        isTorchOn = false
        try {
            videoCapturer?.stopCapture()
        } catch (_: Exception) {}
        try {
            videoCapturer?.dispose()
        } catch (_: Exception) {}
        videoCapturer = null

        try { localVideoTrack?.dispose() } catch (_: Exception) {}
        localVideoTrack = null
        try { localAudioTrack?.dispose() } catch (_: Exception) {}
        localAudioTrack = null
        try { videoSource?.dispose() } catch (_: Exception) {}
        videoSource = null
        try { audioSource?.dispose() } catch (_: Exception) {}
        audioSource = null
        try { surfaceTextureHelper?.dispose() } catch (_: Exception) {}
        surfaceTextureHelper = null
    }

    fun release() {
        stopInternal()
        try {
            if (rendererInitialized) {
                renderer?.release()
                rendererInitialized = false
            }
        } catch (_: Exception) {}
        renderer = null
        try { audioDeviceModule?.release() } catch (_: Exception) {}
        audioDeviceModule = null
        try { factory?.dispose() } catch (_: Exception) {}
        factory = null
        try { eglBase?.release() } catch (_: Exception) {}
        eglBase = null
    }

    private fun createOfferBlocking(
        pc: PeerConnection,
        constraints: MediaConstraints = MediaConstraints()
    ): SessionDescription? {
        val latch = CountDownLatch(1)
        var result: SessionDescription? = null
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                result = sdp
                latch.countDown()
            }
            override fun onCreateFailure(err: String?) { latch.countDown() }
            override fun onSetSuccess() {}
            override fun onSetFailure(err: String?) {}
        }, constraints)
        latch.await(5, TimeUnit.SECONDS)
        return result
    }

    private fun setLocalDescriptionBlocking(pc: PeerConnection, sdp: SessionDescription) {
        val latch = CountDownLatch(1)
        pc.setLocalDescription(object : SdpObserver {
            override fun onSetSuccess() { latch.countDown() }
            override fun onSetFailure(err: String?) { latch.countDown() }
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {}
        }, sdp)
        latch.await(5, TimeUnit.SECONDS)
    }

    private fun setRemoteDescriptionBlocking(pc: PeerConnection, sdp: SessionDescription) {
        val latch = CountDownLatch(1)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() { latch.countDown() }
            override fun onSetFailure(err: String?) { latch.countDown() }
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {}
        }, sdp)
        latch.await(5, TimeUnit.SECONDS)
    }

    private open class EmptyPeerObserver : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {}
    }

    fun captureLiveSnapshot(onResult: (String?, Int, Int) -> Unit) {
        if (!isPreviewActive || isVideoMuted || localVideoTrack == null) {
            mainHandler.post { onResult(null, 0, 0) }
            return
        }
        val targetView = renderer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && targetView != null && targetView.holder?.surface?.isValid == true) {
            mainHandler.post {
                try {
                    val srcW = targetView.width.coerceAtLeast(1)
                    val srcH = targetView.height.coerceAtLeast(1)
                    val maxSide = 420
                    val scale = if (maxOf(srcW, srcH) > maxSide) maxSide.toFloat() / maxOf(srcW, srcH).toFloat() else 1f
                    val outW = (srcW * scale).toInt().coerceAtLeast(64)
                    val outH = (srcH * scale).toInt().coerceAtLeast(64)
                    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    PixelCopy.request(targetView, bmp, { copyResult ->
                        if (copyResult == PixelCopy.SUCCESS) {
                            snapshotExecutor.execute {
                                try {
                                    val out = ByteArrayOutputStream()
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 72, out)
                                    val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                    mainHandler.post { onResult("data:image/jpeg;base64,$b64", outW, outH) }
                                } catch (_: Throwable) {
                                    mainHandler.post { onResult(null, 0, 0) }
                                } finally {
                                    try { bmp.recycle() } catch (_: Exception) {}
                                }
                            }
                        } else {
                            try { bmp.recycle() } catch (_: Exception) {}
                            mainHandler.post { onResult(null, 0, 0) }
                        }
                    }, mainHandler)
                } catch (_: Throwable) {
                    onResult(null, 0, 0)
                }
            }
            return
        }
        mainHandler.post { onResult(null, 0, 0) }
    }

    private fun isOnUnmeteredFastNetwork(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Adaptive smooth 30fps livestream video bitrate profile:
     * - MAINTAIN_FRAMERATE prevents freezing/stuttering during motion or signal dips.
     */
    private fun applyLowBandwidthVideoParams(sender: org.webrtc.RtpSender?, isWhip: Boolean) {
        if (sender == null) return
        try {
            val fastNet = isOnUnmeteredFastNetwork()
            val maxBps = when {
                isWhip && fastNet -> 1_150_000
                isWhip -> 800_000
                fastNet -> 900_000
                else -> 680_000
            }
            val minBps = if (fastNet) 300_000 else 200_000
            val params = sender.parameters
            try {
                params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
            } catch (_: Exception) {}
            for (enc in params.encodings) {
                enc.maxBitrateBps = maxBps
                enc.minBitrateBps = minBps
                enc.maxFramerate = 30
            }
            sender.parameters = params
        } catch (e: Exception) {
            Log.w(TAG, "Video bitrate tuning notice: ${e.message}")
        }
    }

    private fun applyLowBandwidthAudioParams(sender: org.webrtc.RtpSender?) {
        if (sender == null) return
        try {
            val params = sender.parameters
            for (enc in params.encodings) {
                enc.maxBitrateBps = 48_000
            }
            sender.parameters = params
        } catch (_: Exception) {}
    }

    private fun encodeFrameToJpegDataUri(frame: VideoFrame, mirrorHorizontal: Boolean): Triple<String, Int, Int>? {
        val i420 = frame.buffer.toI420() ?: return null
        try {
            val w = i420.width
            val h = i420.height
            if (w <= 0 || h <= 0) return null

            val ySize = w * h
            val uvWidth = (w + 1) / 2
            val uvHeight = (h + 1) / 2
            val nv21 = ByteArray(ySize + uvWidth * uvHeight * 2)

            val yBuf = i420.dataY
            val uBuf = i420.dataU
            val vBuf = i420.dataV
            val yStride = i420.strideY
            val uStride = i420.strideU
            val vStride = i420.strideV

            var pos = 0
            for (row in 0 until h) {
                yBuf.position(row * yStride)
                yBuf.get(nv21, pos, w)
                pos += w
            }
            for (row in 0 until uvHeight) {
                val uRow = row * uStride
                val vRow = row * vStride
                for (col in 0 until uvWidth) {
                    nv21[pos++] = vBuf.get(vRow + col)
                    nv21[pos++] = uBuf.get(uRow + col)
                }
            }

            val rawJpegOut = ByteArrayOutputStream()
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, w, h, null)
            yuvImage.compressToJpeg(Rect(0, 0, w, h), 80, rawJpegOut)
            val rawBytes = rawJpegOut.toByteArray()
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null

            val matrix = Matrix()
            val rot = frame.rotation
            if (rot != 0) {
                matrix.postRotate(rot.toFloat())
            }
            if (mirrorHorizontal) {
                matrix.postScale(-1f, 1f)
            }
            val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (upright !== decoded) decoded.recycle()

            val maxSide = 480
            val curMax = maxOf(upright.width, upright.height)
            val finalBmp = if (curMax > maxSide) {
                val scale = maxSide.toFloat() / curMax.toFloat()
                val tw = (upright.width * scale).toInt().coerceAtLeast(1)
                val th = (upright.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(upright, tw, th, true)
                if (scaled !== upright) upright.recycle()
                scaled
            } else {
                upright
            }

            val outW = finalBmp.width
            val outH = finalBmp.height
            val finalOut = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 72, finalOut)
            finalBmp.recycle()

            val b64 = Base64.encodeToString(finalOut.toByteArray(), Base64.NO_WRAP)
            return Triple("data:image/jpeg;base64,$b64", outW, outH)
        } finally {
            try { i420.release() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TAG = "NativeLiveBroadcaster"
    }
}
