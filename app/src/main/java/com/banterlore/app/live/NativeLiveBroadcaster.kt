package com.banterlore.app.live

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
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
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    private var isFrontCamera = true
    private var isAudioMuted = false
    private var isVideoMuted = false
    private var isPreviewActive = false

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
                if (isPreviewActive && renderer === targetRenderer && videoCapturer != null) {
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
                isFrontCamera = wantFront
                targetRenderer.setMirror(isFrontCamera)

                val pcf = factory ?: return@post
                val vSource = pcf.createVideoSource(false)
                videoSource = vSource

                val capturer = createCamera2Capturer(wantFront)
                if (capturer == null) {
                    Log.e(TAG, "No Camera2 device available")
                    return@post
                }
                videoCapturer = capturer

                val stHelper = SurfaceTextureHelper.create("BanterLoreLiveCap", eglCtx)
                surfaceTextureHelper = stHelper
                capturer.initialize(stHelper, context.applicationContext, vSource.capturerObserver)
                capturer.startCapture(1280, 720, 30)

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
            } catch (e: Exception) {
                Log.e(TAG, "startPreview error", e)
            }
        }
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
                    try {
                        val params = transceiver.sender.parameters
                        for (enc in params.encodings) {
                            enc.maxBitrateBps = 2_500_000
                            enc.maxFramerate = 30
                        }
                        transceiver.sender.parameters = params
                    } catch (_: Exception) {}
                }
                localAudioTrack?.let { at ->
                    val init = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streamIds)
                    pc.addTransceiver(at, init)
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
                localVideoTrack?.let { pc.addTrack(it, streamIds) }
                localAudioTrack?.let { pc.addTrack(it, streamIds) }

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

        try {
            renderer?.let { r -> localVideoTrack?.removeSink(r) }
        } catch (_: Exception) {}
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

    companion object {
        private const val TAG = "NativeLiveBroadcaster"
    }
}
