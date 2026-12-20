package com.banterlore.app.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcConnection
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.RtcEngineEx
import io.agora.rtc2.video.BeautyOptions
import io.agora.rtc2.video.CameraCapturerConfiguration
import io.agora.rtc2.video.VideoCanvas
import io.agora.rtc2.video.VideoEncoderConfiguration
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Hardware-accelerated Agora RTC Engine for BanterLore Livestreaming.
 *
 * Uses Android TextureViews inside a native FrameLayout stage behind a permanently transparent
 * WebView so:
 *  - Zero SurfaceView hole-punch / white-screen issues across Android API 24-36.
 *  - Native hardware rounded-corner clipping (16dp) works cleanly on all devices.
 *  - Supports Single Stream (1 full slot), Rooms (2 simultaneous channels via RtcEngineEx),
 *    and Together (Host + up to 10 multi-guest seats in one Agora channel).
 *  - Primary Certificate is NEVER stored on device; tokens are minted server-side.
 */
class AgoraLiveEngine(
    private val context: Context,
    private val stageContainer: FrameLayout,
    private val anchorViewProvider: () -> View?,
    private val onEvent: (JSONObject) -> Unit
) {

    data class SlotRect(
        val leftRatio: Float,
        val topRatio: Float,
        val widthRatio: Float,
        val heightRatio: Float,
        val cornerRadiusDp: Float,
        val minDpHeight: Int = 0,
        val maxDpHeight: Int = 0
    )

    private data class VideoSlot(
        val slotId: String,
        val textureView: TextureView,
        var boundUid: Int = 0,
        var isSecondary: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var rtcEngine: RtcEngineEx? = null
    @Volatile
    private var currentAppId: String = ""
    @Volatile
    private var isFrontCamera: Boolean = true
    @Volatile
    private var isLocalAudioMuted: Boolean = false
    @Volatile
    private var isLocalVideoMuted: Boolean = false
    @Volatile
    private var isRemoteAudioMuted: Boolean = false
    @Volatile
    private var isBroadcasterRole: Boolean = false
    @Volatile
    private var primaryChannelName: String = ""
    @Volatile
    private var primaryLocalUid: Int = 0
    @Volatile
    private var expectedHostUid: Int = 0

    // Secondary channel for Rooms Partner (via RtcEngineEx.joinChannelEx)
    @Volatile
    private var secondaryConnection: RtcConnection? = null
    @Volatile
    private var secondaryRemoteUid: Int = 0

    private val slots = ConcurrentHashMap<String, VideoSlot>()
    private val desiredRects = ConcurrentHashMap<String, SlotRect>()
    private val hiddenSlots = ConcurrentHashMap.newKeySet<String>()
    private val activePrimaryRemoteUids = ConcurrentHashMap.newKeySet<Int>()

    private val primaryHandler = object : IRtcEngineEventHandler() {
        override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
            Log.d(TAG, "Joined primary channel=$channel uid=$uid elapsed=${elapsed}ms")
            emitEvent("joined", JSONObject().apply {
                put("channel", channel ?: "")
                put("uid", uid)
                put("isSecondary", false)
            })
        }

        override fun onUserJoined(uid: Int, elapsed: Int) {
            Log.d(TAG, "Primary remote user joined uid=$uid")
            activePrimaryRemoteUids.add(uid)
            mainHandler.post {
                bindPrimaryRemoteVideo(uid)
            }
            emitEvent("remote_joined", JSONObject().apply {
                put("uid", uid)
                put("isSecondary", false)
            })
        }

        override fun onFirstRemoteVideoDecoded(uid: Int, width: Int, height: Int, elapsed: Int) {
            Log.d(TAG, "Primary first remote video uid=$uid ${width}x${height}")
            activePrimaryRemoteUids.add(uid)
            mainHandler.post {
                bindPrimaryRemoteVideo(uid)
            }
            emitEvent("remote_video_ready", JSONObject().apply {
                put("uid", uid)
                put("width", width)
                put("height", height)
                put("isSecondary", false)
            })
        }

        override fun onRemoteVideoStateChanged(uid: Int, state: Int, reason: Int, elapsed: Int) {
            if (state == Constants.REMOTE_VIDEO_STATE_STARTING || state == Constants.REMOTE_VIDEO_STATE_DECODING) {
                activePrimaryRemoteUids.add(uid)
                mainHandler.post { bindPrimaryRemoteVideo(uid) }
            }
            emitEvent("remote_video_state", JSONObject().apply {
                put("uid", uid)
                put("state", state)
                put("reason", reason)
                put("isSecondary", false)
            })
        }

        override fun onUserOffline(uid: Int, reason: Int) {
            Log.d(TAG, "Primary remote user offline uid=$uid reason=$reason")
            activePrimaryRemoteUids.remove(uid)
            mainHandler.post {
                removeSlotInternal("remote_$uid")
                val hostSlot = slots["remote_host"]
                if (hostSlot != null && hostSlot.boundUid == uid) {
                    hostSlot.boundUid = 0
                }
            }
            emitEvent("remote_offline", JSONObject().apply {
                put("uid", uid)
                put("reason", reason)
                put("isSecondary", false)
            })
        }

        override fun onTokenPrivilegeWillExpire(token: String?) {
            emitEvent("token_will_expire", JSONObject().apply {
                put("channel", primaryChannelName)
                put("isSecondary", false)
            })
        }

        override fun onError(err: Int) {
            Log.w(TAG, "Agora primary error code=$err")
            emitEvent("error", JSONObject().apply {
                put("code", err)
                put("isSecondary", false)
            })
        }
    }

    private val secondaryHandler = object : IRtcEngineEventHandler() {
        override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
            Log.d(TAG, "Joined secondary (Rooms partner) channel=$channel uid=$uid")
            emitEvent("joined", JSONObject().apply {
                put("channel", channel ?: "")
                put("uid", uid)
                put("isSecondary", true)
            })
        }

        override fun onUserJoined(uid: Int, elapsed: Int) {
            Log.d(TAG, "Secondary remote partner joined uid=$uid")
            secondaryRemoteUid = uid
            mainHandler.post {
                bindSecondaryRemoteVideo(uid)
            }
            emitEvent("remote_joined", JSONObject().apply {
                put("uid", uid)
                put("isSecondary", true)
            })
        }

        override fun onFirstRemoteVideoDecoded(uid: Int, width: Int, height: Int, elapsed: Int) {
            Log.d(TAG, "Secondary first remote video uid=$uid ${width}x${height}")
            secondaryRemoteUid = uid
            mainHandler.post {
                bindSecondaryRemoteVideo(uid)
            }
            emitEvent("remote_video_ready", JSONObject().apply {
                put("uid", uid)
                put("width", width)
                put("height", height)
                put("isSecondary", true)
            })
        }

        override fun onUserOffline(uid: Int, reason: Int) {
            Log.d(TAG, "Secondary remote partner offline uid=$uid")
            if (secondaryRemoteUid == uid) {
                secondaryRemoteUid = 0
            }
            mainHandler.post {
                val pSlot = slots["remote_partner"]
                if (pSlot != null && pSlot.boundUid == uid) {
                    pSlot.boundUid = 0
                }
            }
            emitEvent("remote_offline", JSONObject().apply {
                put("uid", uid)
                put("reason", reason)
                put("isSecondary", true)
            })
        }

        override fun onError(err: Int) {
            Log.w(TAG, "Agora secondary error code=$err")
        }
    }

    private fun ensureEngine(appId: String): RtcEngineEx? {
        val cleanAppId = appId.trim().ifEmpty { DEFAULT_APP_ID }
        val existing = rtcEngine
        if (existing != null && currentAppId == cleanAppId) {
            return existing
        }
        if (existing != null) {
            try {
                existing.stopPreview()
                existing.leaveChannel()
                RtcEngine.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Error recreating RtcEngine: ${e.message}")
            }
            rtcEngine = null
        }

        val safeCtx = this@AgoraLiveEngine.context.applicationContext ?: this@AgoraLiveEngine.context
        return try {
            val config = RtcEngineConfig()
            config.mContext = safeCtx
            config.mAppId = cleanAppId
            config.mEventHandler = primaryHandler
            config.mChannelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
            config.mAudioScenario = Constants.AUDIO_SCENARIO_CHATROOM
            val engine = RtcEngine.create(config) as RtcEngineEx
            engine.enableVideo()
            engine.enableAudio()
            engine.setAudioProfile(Constants.AUDIO_PROFILE_DEFAULT)
            engine.setChannelProfile(Constants.CHANNEL_PROFILE_LIVE_BROADCASTING)
            engine.setDefaultAudioRoutetoSpeakerphone(true)
            engine.setEnableSpeakerphone(true)
            engine.enableDualStreamMode(true)
            engine.setRemoteDefaultVideoStreamType(Constants.VIDEO_STREAM_HIGH)
            engine.setLocalPublishFallbackOption(Constants.STREAM_FALLBACK_OPTION_AUDIO_ONLY)
            engine.setRemoteSubscribeFallbackOption(Constants.STREAM_FALLBACK_OPTION_AUDIO_ONLY)
            engine.setVideoEncoderConfiguration(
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
            currentAppId = cleanAppId
            rtcEngine = engine
            Log.d(TAG, "Agora RtcEngineEx initialized successfully")
            engine
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Agora RtcEngineEx", e)
            emitEvent("error", JSONObject().apply {
                put("code", -1)
                put("message", e.message ?: "Agora initialization failed")
            })
            null
        }
    }

    fun startLocalPreview(appId: String, facing: String) {
        mainHandler.post {
            try {
                val engine = ensureEngine(appId) ?: return@post
                isFrontCamera = !"environment".equals(facing, ignoreCase = true)
                stageContainer.visibility = View.VISIBLE

                val camDir = if (isFrontCamera) {
                    CameraCapturerConfiguration.CAMERA_DIRECTION.CAMERA_FRONT
                } else {
                    CameraCapturerConfiguration.CAMERA_DIRECTION.CAMERA_REAR
                }
                engine.setCameraCapturerConfiguration(CameraCapturerConfiguration(camDir))
                engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
                isBroadcasterRole = true
                engine.enableLocalVideo(true)
                engine.enableLocalAudio(true)

                val localSlot = getOrCreateSlot("local")
                localSlot.textureView.visibility = if (isLocalVideoMuted) View.INVISIBLE else View.VISIBLE
                hiddenSlots.remove("local")

                val mirror = if (isFrontCamera) {
                    Constants.VIDEO_MIRROR_MODE_ENABLED
                } else {
                    Constants.VIDEO_MIRROR_MODE_DISABLED
                }
                engine.setupLocalVideo(
                    VideoCanvas(localSlot.textureView, Constants.RENDER_MODE_HIDDEN, 0, mirror)
                )
                engine.startPreview()
                applyRectToSlot(localSlot, desiredRects["local"] ?: SlotRect(0f, 0f, 1f, 1f, 0f))

                // Subtle natural clarity on front camera
                applyFrontClarityInternal(engine, isFrontCamera)
            } catch (e: Exception) {
                Log.e(TAG, "startLocalPreview error", e)
            }
        }
    }

    fun joinPrimaryChannel(
        appId: String,
        token: String,
        channelName: String,
        uid: Int,
        isBroadcaster: Boolean,
        hostUidHint: Int = 0
    ) {
        mainHandler.post {
            try {
                val engine = ensureEngine(appId) ?: return@post
                val cleanChannel = channelName.trim()
                if (cleanChannel.isEmpty()) return@post

                stageContainer.visibility = View.VISIBLE
                expectedHostUid = hostUidHint

                // If already in a different primary channel, leave first
                if (primaryChannelName.isNotEmpty() && primaryChannelName != cleanChannel) {
                    try {
                        engine.leaveChannel()
                    } catch (_: Exception) {}
                    activePrimaryRemoteUids.clear()
                }

                primaryChannelName = cleanChannel
                primaryLocalUid = uid
                isBroadcasterRole = isBroadcaster

                val options = ChannelMediaOptions().apply {
                    channelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                    clientRoleType = if (isBroadcaster) {
                        Constants.CLIENT_ROLE_BROADCASTER
                    } else {
                        Constants.CLIENT_ROLE_AUDIENCE
                    }
                    audienceLatencyLevel = Constants.AUDIENCE_LATENCY_LEVEL_ULTRA_LOW_LATENCY
                    publishCameraTrack = isBroadcaster && !isLocalVideoMuted
                    publishMicrophoneTrack = isBroadcaster && !isLocalAudioMuted
                    autoSubscribeAudio = true
                    autoSubscribeVideo = true
                }

                if (isBroadcaster) {
                    engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
                    engine.enableLocalVideo(!isLocalVideoMuted)
                    engine.enableLocalAudio(true)
                    engine.muteLocalAudioStream(isLocalAudioMuted)
                    engine.muteLocalVideoStream(isLocalVideoMuted)
                    val localSlot = getOrCreateSlot("local")
                    val mirror = if (isFrontCamera) {
                        Constants.VIDEO_MIRROR_MODE_ENABLED
                    } else {
                        Constants.VIDEO_MIRROR_MODE_DISABLED
                    }
                    engine.setupLocalVideo(
                        VideoCanvas(localSlot.textureView, Constants.RENDER_MODE_HIDDEN, 0, mirror)
                    )
                    engine.startPreview()
                    applyRectToSlot(localSlot, desiredRects["local"] ?: SlotRect(0f, 0f, 1f, 1f, 0f))
                } else {
                    engine.setClientRole(Constants.CLIENT_ROLE_AUDIENCE)
                    engine.muteAllRemoteAudioStreams(isRemoteAudioMuted)
                }

                val rc = engine.joinChannel(token.ifBlank { null }, cleanChannel, uid, options)
                Log.d(TAG, "joinPrimaryChannel($cleanChannel, uid=$uid, broadcaster=$isBroadcaster) rc=$rc")
                if (rc != 0) {
                    emitEvent("error", JSONObject().apply {
                        put("code", rc)
                        put("message", "Agora joinChannel returned $rc")
                    })
                }
            } catch (e: Exception) {
                Log.e(TAG, "joinPrimaryChannel error", e)
            }
        }
    }

    fun joinSecondaryChannel(appId: String, token: String, channelName: String, uid: Int) {
        mainHandler.post {
            try {
                val engine = ensureEngine(appId) ?: return@post
                val cleanChannel = channelName.trim()
                if (cleanChannel.isEmpty()) return@post

                // Leave previous secondary channel if switching Rooms partners
                leaveSecondaryChannelInternal(engine)

                stageContainer.visibility = View.VISIBLE
                val conn = RtcConnection(cleanChannel, uid)
                secondaryConnection = conn
                secondaryRemoteUid = 0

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
                Log.d(TAG, "joinSecondaryChannel($cleanChannel, uid=$uid) rc=$rc")
            } catch (e: Exception) {
                Log.e(TAG, "joinSecondaryChannel error", e)
            }
        }
    }

    fun leaveSecondaryChannel() {
        mainHandler.post {
            val engine = rtcEngine ?: return@post
            leaveSecondaryChannelInternal(engine)
        }
    }

    fun leavePrimaryChannelOnly() {
        mainHandler.post {
            try {
                val engine = rtcEngine
                if (engine != null) {
                    try { engine.stopPreview() } catch (_: Exception) {}
                    try { engine.leaveChannel() } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "leavePrimaryChannelOnly notice: ${e.message}")
            }
            primaryChannelName = ""
            primaryLocalUid = 0
            expectedHostUid = 0
            isBroadcasterRole = false
            isRemoteAudioMuted = false
            activePrimaryRemoteUids.clear()
            desiredRects.remove("remote_host")
            desiredRects.remove("local")
            hiddenSlots.remove("remote_host")
            hiddenSlots.remove("local")
            removeSlotInternal("remote_host")
            removeSlotInternal("local")
            if (slots.isEmpty()) {
                try {
                    stageContainer.visibility = View.GONE
                } catch (_: Exception) {}
            }
        }
    }

    private fun leaveSecondaryChannelInternal(engine: RtcEngineEx) {
        val conn = secondaryConnection
        if (conn != null) {
            try {
                engine.leaveChannelEx(conn)
            } catch (e: Exception) {
                Log.w(TAG, "leaveChannelEx notice: ${e.message}")
            }
            secondaryConnection = null
            secondaryRemoteUid = 0
        }
        removeSlotInternal("remote_partner")
    }

    /**
     * Promotes or demotes a viewer joining/leaving a Together multi-guest seat.
     */
    fun switchRole(isBroadcaster: Boolean, newToken: String?, enableCamera: Boolean, enableMic: Boolean) {
        mainHandler.post {
            try {
                val engine = rtcEngine ?: return@post
                if (!newToken.isNullOrBlank()) {
                    engine.renewToken(newToken)
                }
                isBroadcasterRole = isBroadcaster
                isLocalVideoMuted = !enableCamera
                isLocalAudioMuted = !enableMic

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
                engine.updateChannelMediaOptions(options)

                if (isBroadcaster) {
                    engine.enableLocalAudio(true)
                    engine.muteLocalAudioStream(!enableMic)
                    engine.enableLocalVideo(enableCamera)
                    engine.muteLocalVideoStream(!enableCamera)
                    if (enableCamera) {
                        val localSlot = getOrCreateSlot("local")
                        localSlot.textureView.visibility = View.VISIBLE
                        hiddenSlots.remove("local")
                        val mirror = if (isFrontCamera) {
                            Constants.VIDEO_MIRROR_MODE_ENABLED
                        } else {
                            Constants.VIDEO_MIRROR_MODE_DISABLED
                        }
                        engine.setupLocalVideo(
                            VideoCanvas(localSlot.textureView, Constants.RENDER_MODE_HIDDEN, 0, mirror)
                        )
                        engine.startPreview()
                        desiredRects["local"]?.let { applyRectToSlot(localSlot, it) }
                    } else {
                        hideSlotInternal("local")
                        engine.stopPreview()
                    }
                } else {
                    engine.muteLocalAudioStream(true)
                    engine.muteLocalVideoStream(true)
                    engine.stopPreview()
                    removeSlotInternal("local")
                }
            } catch (e: Exception) {
                Log.e(TAG, "switchRole error", e)
            }
        }
    }

    fun renewPrimaryToken(token: String) {
        mainHandler.post {
            try {
                if (token.isNotBlank()) {
                    rtcEngine?.renewToken(token)
                }
            } catch (_: Exception) {}
        }
    }

    private fun bindPrimaryRemoteVideo(uid: Int) {
        val engine = rtcEngine ?: return
        // Bind to specific slot "remote_<uid>" if requested (Together seats)
        val specificSlotId = "remote_$uid"
        val wantsSpecific = desiredRects.containsKey(specificSlotId) || slots.containsKey(specificSlotId)

        // Bind to "remote_host" if this uid matches expectedHostUid OR viewer wants host video and none bound yet
        val hostSlotRequested = desiredRects.containsKey("remote_host") || slots.containsKey("remote_host")
        val isHostUid = (expectedHostUid != 0 && uid == expectedHostUid) ||
            (expectedHostUid == 0 && !isBroadcasterRole && (slots["remote_host"]?.boundUid ?: 0) == 0)

        if (hostSlotRequested && isHostUid) {
            val slot = getOrCreateSlot("remote_host")
            slot.boundUid = uid
            slot.isSecondary = false
            engine.setupRemoteVideo(
                VideoCanvas(slot.textureView, Constants.RENDER_MODE_HIDDEN, uid)
            )
            desiredRects["remote_host"]?.let { applyRectToSlot(slot, it) }
        } else if (wantsSpecific || (isBroadcasterRole && uid != primaryLocalUid)) {
            val slot = getOrCreateSlot(specificSlotId)
            slot.boundUid = uid
            slot.isSecondary = false
            engine.setupRemoteVideo(
                VideoCanvas(slot.textureView, Constants.RENDER_MODE_HIDDEN, uid)
            )
            desiredRects[specificSlotId]?.let { applyRectToSlot(slot, it) }
        }
    }

    private fun bindSecondaryRemoteVideo(uid: Int) {
        val engine = rtcEngine ?: return
        val conn = secondaryConnection ?: return
        val slot = getOrCreateSlot("remote_partner")
        slot.boundUid = uid
        slot.isSecondary = true
        engine.setupRemoteVideoEx(
            VideoCanvas(slot.textureView, Constants.RENDER_MODE_HIDDEN, uid),
            conn
        )
        desiredRects["remote_partner"]?.let { applyRectToSlot(slot, it) }
    }

    fun setSlotRect(
        slotId: String,
        leftRatio: Float,
        topRatio: Float,
        widthRatio: Float,
        heightRatio: Float,
        cornerRadiusDp: Float,
        minDpHeight: Int = 0,
        maxDpHeight: Int = 0
    ) {
        val cleanId = slotId.trim().ifEmpty { "local" }
        val rect = SlotRect(leftRatio, topRatio, widthRatio, heightRatio, cornerRadiusDp, minDpHeight, maxDpHeight)
        desiredRects[cleanId] = rect
        hiddenSlots.remove(cleanId)
        mainHandler.post {
            stageContainer.visibility = View.VISIBLE
            val existing = slots[cleanId]
            if (existing != null) {
                applyRectToSlot(existing, rect)
            } else if (cleanId == "remote_host") {
                // If host remote video already arrived before rect was registered, bind now!
                val candidate = if (expectedHostUid != 0 && activePrimaryRemoteUids.contains(expectedHostUid)) {
                    expectedHostUid
                } else {
                    activePrimaryRemoteUids.firstOrNull() ?: 0
                }
                if (candidate != 0) {
                    bindPrimaryRemoteVideo(candidate)
                }
            } else if (cleanId == "remote_partner" && secondaryRemoteUid != 0) {
                bindSecondaryRemoteVideo(secondaryRemoteUid)
            } else if (cleanId.startsWith("remote_")) {
                val uid = cleanId.removePrefix("remote_").toIntOrNull() ?: 0
                if (uid != 0 && activePrimaryRemoteUids.contains(uid)) {
                    bindPrimaryRemoteVideo(uid)
                }
            }
        }
    }

    fun hideSlot(slotId: String) {
        val cleanId = slotId.trim()
        if (cleanId.isEmpty()) return
        hiddenSlots.add(cleanId)
        mainHandler.post {
            hideSlotInternal(cleanId)
        }
    }

    private fun hideSlotInternal(slotId: String) {
        slots[slotId]?.textureView?.visibility = View.GONE
    }

    private fun removeSlotInternal(slotId: String) {
        val removed = slots.remove(slotId) ?: return
        try {
            stageContainer.removeView(removed.textureView)
        } catch (_: Exception) {}
    }

    private fun getOrCreateSlot(slotId: String): VideoSlot {
        val existing = slots[slotId]
        if (existing != null) {
            if (existing.textureView.parent == null) {
                stageContainer.addView(existing.textureView)
            }
            return existing
        }
        val tv = TextureView(context)
        tv.isOpaque = true
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.START
        )
        tv.layoutParams = lp
        stageContainer.addView(tv)
        val created = VideoSlot(slotId, tv)
        slots[slotId] = created
        return created
    }

    private fun applyRectToSlot(slot: VideoSlot, rect: SlotRect) {
        val tv = slot.textureView
        if (hiddenSlots.contains(slot.slotId)) {
            tv.visibility = View.GONE
            return
        }
        if (slot.slotId == "local" && isLocalVideoMuted) {
            tv.visibility = View.INVISIBLE
            return
        }
        tv.visibility = View.VISIBLE

        val density = context.resources.displayMetrics.density
        val anchor = anchorViewProvider()
        val padLeft = anchor?.paddingLeft ?: 0
        val padTop = anchor?.paddingTop ?: 0
        val padRight = anchor?.paddingRight ?: 0
        val padBottom = anchor?.paddingBottom ?: 0

        val parentW = when {
            anchor != null && anchor.width > 0 -> anchor.width
            stageContainer.width > 0 -> stageContainer.width
            else -> context.resources.displayMetrics.widthPixels
        }
        val parentH = when {
            anchor != null && anchor.height > 0 -> anchor.height
            stageContainer.height > 0 -> stageContainer.height
            else -> context.resources.displayMetrics.heightPixels
        }

        val availW = maxOf(1, parentW - padLeft - padRight)
        val availH = maxOf(1, parentH - padTop - padBottom)

        val safeRadiusDp = maxOf(0f, rect.cornerRadiusDp)
        val isFull = rect.leftRatio <= 0.001f &&
            rect.topRatio <= 0.001f &&
            rect.widthRatio >= 0.999f &&
            rect.heightRatio >= 0.999f &&
            rect.minDpHeight <= 0 &&
            rect.maxDpHeight <= 0 &&
            safeRadiusDp <= 0.5f

        val lp = (tv.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.START
        )
        lp.gravity = Gravity.TOP or Gravity.START

        if (isFull) {
            lp.width = availW
            lp.height = availH
            lp.leftMargin = (anchor?.left ?: 0) + padLeft
            lp.topMargin = (anchor?.top ?: 0) + padTop
            if (Build.VERSION.SDK_INT >= 21) {
                tv.clipToOutline = false
                tv.outlineProvider = ViewOutlineProvider.BACKGROUND
            }
        } else {
            val lR = rect.leftRatio.coerceIn(0f, 0.95f)
            val tR = rect.topRatio.coerceIn(0f, 0.95f)
            val wR = rect.widthRatio.coerceIn(0.05f, 1f - lR)
            val hR = rect.heightRatio.coerceIn(0.05f, 1f - tR)

            val targetW = maxOf(1, Math.round(availW * wR))
            var targetH = maxOf(1, Math.round(availH * hR))
            if (rect.minDpHeight > 0) {
                targetH = maxOf(Math.round(rect.minDpHeight * density), targetH)
            }
            if (rect.maxDpHeight > 0) {
                targetH = minOf(Math.round(rect.maxDpHeight * density), targetH)
            }

            lp.width = targetW
            lp.height = targetH
            lp.leftMargin = (anchor?.left ?: 0) + padLeft + Math.round(availW * lR)
            lp.topMargin = (anchor?.top ?: 0) + padTop + Math.round(availH * tR)

            if (Build.VERSION.SDK_INT >= 21) {
                val radiusPx = safeRadiusDp * density
                if (radiusPx > 0.5f) {
                    tv.outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                        }
                    }
                    tv.clipToOutline = true
                } else {
                    tv.clipToOutline = false
                    tv.outlineProvider = ViewOutlineProvider.BACKGROUND
                }
            }
        }

        tv.layoutParams = lp
        tv.requestLayout()
    }

    fun flipCamera(onFlipped: (Boolean) -> Unit) {
        mainHandler.post {
            try {
                val engine = rtcEngine ?: return@post
                val rc = engine.switchCamera()
                if (rc == 0) {
                    isFrontCamera = !isFrontCamera
                    val localSlot = slots["local"]
                    if (localSlot != null) {
                        val mirror = if (isFrontCamera) {
                            Constants.VIDEO_MIRROR_MODE_ENABLED
                        } else {
                            Constants.VIDEO_MIRROR_MODE_DISABLED
                        }
                        engine.setLocalRenderMode(Constants.RENDER_MODE_HIDDEN, mirror)
                    }
                    applyFrontClarityInternal(engine, isFrontCamera)
                    onFlipped(isFrontCamera)
                }
            } catch (e: Exception) {
                Log.w(TAG, "flipCamera notice: ${e.message}")
            }
        }
    }

    fun setAudioMuted(muted: Boolean) {
        isLocalAudioMuted = muted
        mainHandler.post {
            try {
                rtcEngine?.muteLocalAudioStream(muted)
            } catch (_: Exception) {}
        }
    }

    fun setVideoMuted(muted: Boolean) {
        isLocalVideoMuted = muted
        mainHandler.post {
            try {
                val engine = rtcEngine
                engine?.muteLocalVideoStream(muted)
                engine?.enableLocalVideo(!muted)
                val localSlot = slots["local"]
                if (localSlot != null) {
                    localSlot.textureView.visibility = if (muted) View.INVISIBLE else View.VISIBLE
                }
            } catch (_: Exception) {}
        }
    }

    fun setRemoteAudioMuted(muted: Boolean) {
        isRemoteAudioMuted = muted
        mainHandler.post {
            try {
                val engine = rtcEngine ?: return@post
                engine.muteAllRemoteAudioStreams(muted)
                secondaryConnection?.let { conn ->
                    engine.muteAllRemoteAudioStreamsEx(muted, conn)
                }
            } catch (_: Exception) {}
        }
    }

    fun setTorchEnabled(enabled: Boolean) {
        mainHandler.post {
            try {
                val engine = rtcEngine ?: return@post
                if (!isFrontCamera && engine.isCameraTorchSupported) {
                    engine.setCameraTorchOn(enabled)
                }
            } catch (_: Exception) {}
        }
    }

    fun setFrontClarityEnabled(enabled: Boolean) {
        mainHandler.post {
            val engine = rtcEngine ?: return@post
            applyFrontClarityInternal(engine, enabled && isFrontCamera)
        }
    }

    private fun applyFrontClarityInternal(engine: RtcEngineEx, enable: Boolean) {
        try {
            val opts = BeautyOptions().apply {
                lighteningContrastLevel = BeautyOptions.LIGHTENING_CONTRAST_NORMAL
                lighteningLevel = if (enable) 0.15f else 0f
                smoothnessLevel = if (enable) 0.25f else 0f
                rednessLevel = 0.05f
                sharpnessLevel = if (enable) 0.20f else 0f
            }
            engine.setBeautyEffectOptions(enable, opts)
        } catch (_: Exception) {}
    }

    fun captureLocalSnapshot(callback: (String?, Int, Int) -> Unit) {
        mainHandler.post {
            try {
                val tv = slots["local"]?.textureView
                if (tv == null || !tv.isAvailable || tv.width <= 0 || tv.height <= 0) {
                    callback(null, 0, 0)
                    return@post
                }
                val bmp: Bitmap? = tv.getBitmap(480, 640)
                if (bmp == null) {
                    callback(null, 0, 0)
                    return@post
                }
                bgExecutor.execute {
                    try {
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
                        val w = bmp.width
                        val h = bmp.height
                        bmp.recycle()
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        callback("data:image/jpeg;base64,$b64", w, h)
                    } catch (e: Exception) {
                        callback(null, 0, 0)
                    }
                }
            } catch (e: Exception) {
                callback(null, 0, 0)
            }
        }
    }

    fun isActive(): Boolean {
        return stageContainer.visibility == View.VISIBLE && slots.isNotEmpty()
    }

    fun stopAll() {
        mainHandler.post {
            try {
                val engine = rtcEngine
                if (engine != null) {
                    leaveSecondaryChannelInternal(engine)
                    try { engine.stopPreview() } catch (_: Exception) {}
                    try { engine.leaveChannel() } catch (_: Exception) {}
                    try { engine.setupLocalVideo(VideoCanvas(null)) } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "stopAll notice: ${e.message}")
            }
            primaryChannelName = ""
            primaryLocalUid = 0
            expectedHostUid = 0
            isBroadcasterRole = false
            isLocalAudioMuted = false
            isLocalVideoMuted = false
            isRemoteAudioMuted = false
            activePrimaryRemoteUids.clear()
            desiredRects.clear()
            hiddenSlots.clear()
            slots.clear()
            try {
                stageContainer.removeAllViews()
                stageContainer.visibility = View.GONE
            } catch (_: Exception) {}
        }
    }

    fun release() {
        stopAll()
        val engineToDestroy = rtcEngine
        rtcEngine = null
        currentAppId = ""
        if (engineToDestroy != null) {
            bgExecutor.execute {
                try {
                    RtcEngine.destroy()
                } catch (_: Exception) {}
            }
        }
    }

    private fun emitEvent(type: String, payload: JSONObject) {
        try {
            payload.put("type", type)
            onEvent(payload)
        } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "BanterLoreAgora"
        // Public Agora App ID (never store App Certificate on client!)
        const val DEFAULT_APP_ID = "a003618eaa434a408d60897ed33dfb61"
    }
}
