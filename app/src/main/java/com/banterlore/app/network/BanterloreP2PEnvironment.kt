package com.banterlore.app.network

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.webrtc.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

// --- Data Models for Direct P2P Protocols ---
@Serializable
sealed class P2PEvent {
    @Serializable
    data class TextMessage(val messageId: String, val text: String, val timestamp: Long) : P2PEvent()

    @Serializable
    data class TypingStatus(val isTyping: Boolean) : P2PEvent()

    @Serializable
    data class ReadReceipt(val messageId: String, val timestamp: Long) : P2PEvent()
}

interface BanterloreP2PListener {
    fun onTextMessageReceived(msg: P2PEvent.TextMessage)
    fun onTypingStatusChanged(isTyping: Boolean)
    fun onReadReceiptReceived(receipt: P2PEvent.ReadReceipt)
    fun onFileReceived(file: File)
    fun onRemoteVideoTrackAdded(track: VideoTrack)
}

class BanterloreP2PEnvironment(
    private val context: Context,
    private val listener: BanterloreP2PListener
) {
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null

    // Media Capture Tracks
    private var localVideoTrack: VideoTrack? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoCapturer: VideoCapturer? = null

    private val incomingFileBuffer = ByteArrayOutputStream()
    private val jsonFormatter = Json { ignoreUnknownKeys = true }

    init {
        initWebRTCFactory()
    }

    private fun initWebRTCFactory() {
        val options = PeerConnectionFactory.InitializationOptions.builder(context)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(options)

        val eglContext = EglBase.create().eglBaseContext
        val encoderFactory = DefaultVideoEncoderFactory(eglContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglContext)

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    fun initPeerConnection(iceServers: List<PeerConnection.IceServer>, onIceCandidateGenerated: (IceCandidate) -> Unit) {
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers)
        
        peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                onIceCandidateGenerated(candidate)
            }

            override fun onDataChannel(remoteChannel: DataChannel) {
                dataChannel = remoteChannel
                setupDataChannelListeners()
            }

            override fun onAddTrack(rtpReceiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                rtpReceiver?.track()?.let { track ->
                    if (track is VideoTrack) {
                        listener.onRemoteVideoTrackAdded(track)
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onRenegotiationNeeded() {}
        })
    }

    // --- 1. MEDIA CALLING (Audio & Video) ---
    fun startLocalMediaCapture(localRenderer: SurfaceViewRenderer) {
        val eglContext = EglBase.create().eglBaseContext
        localRenderer.init(eglContext, null)

        val videoSource = peerConnectionFactory?.createVideoSource(false)
        videoCapturer = createCameraCapturer()
        videoCapturer?.initialize(SurfaceTextureHelper.create("WebRTC_CaptureThread", eglContext), context, videoSource?.capturerObserver)
        videoCapturer?.startCapture(1280, 720, 30)

        localVideoTrack = peerConnectionFactory?.createVideoTrack("100", videoSource)
        localVideoTrack?.addSink(localRenderer)

        val audioSource = peerConnectionFactory?.createAudioSource(MediaConstraints())
        localAudioTrack = peerConnectionFactory?.createAudioTrack("101", audioSource)

        peerConnection?.addTrack(localVideoTrack, listOf("banterlore_media_stream"))
        peerConnection?.addTrack(localAudioTrack, listOf("banterlore_media_stream"))
    }

    private fun createCameraCapturer(): VideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        val deviceNames = enumerator.deviceNames
        for (deviceName in deviceNames) {
            if (enumerator.isFrontFacing(deviceName)) {
                return enumerator.createCapturer(deviceName, null)
            }
        }
        return null
    }

    // --- 2. DATA CHANNEL PROTOCOLS ---
    fun createSenderDataChannel() {
        val init = DataChannel.Init()
        dataChannel = peerConnection?.createDataChannel("banterlore_p2p_channel", init)
        setupDataChannelListeners()
    }

    private fun setupDataChannelListeners() {
        dataChannel?.registerObserver(object : DataChannel.Observer {
            override fun onStateChange() {}

            override fun onMessage(buffer: DataChannel.Buffer) {
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)

                if (buffer.binary) {
                    incomingFileBuffer.write(bytes)
                } else {
                    val jsonString = String(bytes, Charsets.UTF_8)
                    when (val event = jsonFormatter.decodeFromString<P2PEvent>(jsonString)) {
                        is P2PEvent.TextMessage -> listener.onTextMessageReceived(event)
                        is P2PEvent.TypingStatus -> listener.onTypingStatusChanged(event.isTyping)
                        is P2PEvent.ReadReceipt -> listener.onReadReceiptReceived(event)
                    }
                }
            }

            override fun onBufferedAmountChange(amount: Long) {}
        })
    }

    private fun sendP2PPayload(event: P2PEvent) {
        val payload = jsonFormatter.encodeToString(event)
        val buffer = ByteBuffer.wrap(payload.toByteArray(Charsets.UTF_8))
        dataChannel?.send(DataChannel.Buffer(buffer, false))
    }

    // --- Public P2P Actions ---
    fun sendTextMessage(id: String, text: String) {
        sendP2PPayload(P2PEvent.TextMessage(id, text, System.currentTimeMillis()))
    }

    fun sendTypingIndicator(isTyping: Boolean) {
        sendP2PPayload(P2PEvent.TypingStatus(isTyping))
    }

    fun sendReadReceipt(messageId: String) {
        sendP2PPayload(P2PEvent.ReadReceipt(messageId, System.currentTimeMillis()))
    }

    fun sendFile(file: File, chunkSize: Int = 16384) {
        val bytes = file.readBytes()
        var offset = 0
        while (offset < bytes.size) {
            val length = Math.min(chunkSize, bytes.size - offset)
            val chunkBuffer = ByteBuffer.wrap(bytes, offset, length)
            dataChannel?.send(DataChannel.Buffer(chunkBuffer, true))
            offset += length
        }
    }

    fun close() {
        videoCapturer?.stopCapture()
        dataChannel?.close()
        peerConnection?.close()
    }
}
