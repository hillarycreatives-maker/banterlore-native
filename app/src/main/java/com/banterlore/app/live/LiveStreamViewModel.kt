package com.banterlore.app.live

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class LiveUiState(
    val role: LiveRole = LiveRole.HOST,
    val setupStep: Int = 1, // 1=Mode, 2=Details, 3=Gifts/Spots (Host only, before going live)
    val isLiveActive: Boolean = false,
    val isStarting: Boolean = false,
    val streamEndedSummary: Boolean = false,
    val streamEndedByHostNotice: Boolean = false,
    val mode: LiveMode = LiveMode.SOLO,
    val title: String = "",
    val welcomeMessage: String = "",
    val coverUri: Uri? = null,
    val uploadedCoverUrl: String? = null,
    val togetherSlots: Int = 4,
    val giftGoals: List<LiveGiftGoal> = emptyList(),
    val selectedGiftCategory: String = "All",
    val activeStream: LiveStreamRecord? = null,
    val hostDisplayName: String = "Loading...",
    val hostUsername: String = "",
    val hostAvatarUrl: String? = null,
    val myUserId: String = "",
    val elapsedSeconds: Int = 0,
    val viewerCount: Int = 1,
    val likesCount: Int = 0,
    val coinsReceived: Int = 0,
    val chatMessages: List<LiveChatMessage> = emptyList(),
    val floatingHearts: List<FloatingHeart> = emptyList(),
    val activePoll: LivePoll? = null,
    val questions: List<LiveQuestion> = emptyList(),
    val roomsPartner: RoomsPartner? = null,
    val roomsSearching: Boolean = false,
    val togetherGuests: List<TogetherGuest> = emptyList(),
    val togetherRequests: List<TogetherJoinRequest> = emptyList(),
    val togetherInvitedUserIds: Set<String> = emptySet(),
    val viewerJoinedSeat: Boolean = false,
    val pendingTogetherSeatInvite: Boolean = false,
    val joiningTogetherSeat: Boolean = false,
    val viewerHalfMode: Boolean = false,
    val viewerHalfCommentsOpen: Boolean = false,
    val recommendedStreams: List<LiveStreamRecord> = emptyList(),
    val walletBalance: Double = 0.0,
    val walletLoaded: Boolean = false,
    val sendingGift: Boolean = false,
    val insufficientCoinsRequired: Int? = null,
    val isFollowingHost: Boolean = false,
    val followLoading: Boolean = false,
    val likeComboCount: Int = 0,
    val likeComboVisible: Boolean = false,
    val permissionsGranted: Boolean = false,
    val statusBanner: String? = null,
    val toastMessage: String? = null
)

class LiveStreamViewModel(application: Application) : AndroidViewModel(application) {

    private val appCtx = application.applicationContext
    private val supabase = LiveSupabaseService(appCtx)

    val agoraController: NativeAgoraController = NativeAgoraController(appCtx) { channelName, isSecondary ->
        if (!isSecondary) {
            viewModelScope.launch {
                val sessionEpoch = sessionGuard.current()
                val st = _uiState.value
                val activeChannel = st.activeStream?.id?.let { AgoraChannelMath.streamIdToChannel(it) }
                if (!st.isLiveActive || activeChannel != channelName) return@launch
                val uid = AgoraChannelMath.userIdToAgoraUid(st.myUserId.ifBlank { "guest" })
                val roleStr = if (agoraController.state.value.isBroadcaster) "publisher" else "subscriber"
                val tk = supabase.fetchAgoraToken(channelName, roleStr, uid)
                if (tk.ok && sessionGuard.isCurrent(sessionEpoch) &&
                    _uiState.value.activeStream?.id == st.activeStream?.id &&
                    agoraState.value.channelName == channelName &&
                    agoraState.value.isBroadcaster == roleStr.equals("publisher", ignoreCase = true)
                ) {
                    agoraController.renewPrimaryToken(tk.token, channelName)
                }
            }
        }
    }

    val agoraState: StateFlow<AgoraStatusState> = agoraController.state

    private val _uiState = MutableStateFlow(LiveUiState())
    val uiState: StateFlow<LiveUiState> = _uiState.asStateFlow()

    private var realtimeSession: LiveSupabaseService.RealtimeSession? = null
    private var timerJob: Job? = null
    private var roomsPollJob: Job? = null
    private var globalHeartbeatJob: Job? = null
    private var viewerWatchdogJob: Job? = null
    private var likeComboHideJob: Job? = null
    private var lastLikePersistMs: Long = 0L
    private var hasUnflushedLikes: Boolean = false
    private val heartSeq = AtomicLong(1L)
    private val sessionGuard = LiveSessionGuard()
    private val roomsConnectionSeq = AtomicLong(0L)
    private val primaryConnectionSeq = AtomicLong(0L)
    private var initialized = false

    fun initHostMode(initialModeWire: String?, preferredPartnerJson: String?) {
        if (initialized) return
        initialized = true
        SupabaseClient.init(appCtx)
        val uid = SupabaseClient.currentUserId.orEmpty()
        // Together remains implemented but is unavailable until its production rollout.
        val requestedMode = LiveMode.fromWire(initialModeWire)
        val mode = if (requestedMode == LiveMode.TOGETHER) LiveMode.SOLO else requestedMode
        val startStep = if (mode == LiveMode.ROOMS) 2 else 1

        _uiState.update {
            it.copy(
                role = LiveRole.HOST,
                mode = mode,
                setupStep = startStep,
                myUserId = uid,
                hostDisplayName = SupabaseClient.currentUserName?.takeIf { n -> n.isNotBlank() && !n.equals("creator", ignoreCase = true) } ?: "Loading...",
                hostUsername = SupabaseClient.currentUserHandle?.takeIf { h -> h.isNotBlank() && !h.equals("creator", ignoreCase = true) } ?: ""
            )
        }

        if (uid.isNotBlank()) {
            viewModelScope.launch {
                val (dn, un, av) = supabase.fetchUserProfile(uid)
                _uiState.update {
                    it.copy(
                        hostDisplayName = dn.ifBlank { un.ifBlank { it.hostDisplayName } },
                        hostUsername = un.ifBlank { it.hostUsername },
                        hostAvatarUrl = av ?: it.hostAvatarUrl
                    )
                }
            }
            refreshWalletBalance()
        }

        if (!preferredPartnerJson.isNullOrBlank()) {
            try {
                val o = JSONObject(preferredPartnerJson)
                val pStream = o.optString("stream_id")
                if (pStream.isNotBlank()) {
                    _uiState.update {
                        it.copy(
                            roomsPartner = RoomsPartner(
                                streamId = pStream,
                                userId = o.optString("user_id"),
                                displayName = o.optString("display_name").takeIf { n -> n.isNotBlank() && !n.equals("creator", ignoreCase = true) }
                                    ?: o.optString("username").takeIf { n -> n.isNotBlank() && !n.equals("creator", ignoreCase = true) }
                                    ?: "Loading...",
                                username = o.optString("username"),
                                avatarUrl = o.optString("avatar_url").takeIf { a -> a.isNotBlank() && a != "null" },
                                title = o.optString("title")
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun initViewerMode(streamJson: String) {
        if (initialized) return
        initialized = true
        SupabaseClient.init(appCtx)
        val myUid = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: "viewer_${System.currentTimeMillis().toString(36)}"
        val myName = SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
        val myHandle = SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "viewer"

        val parsed = parseStreamRecord(streamJson) ?: return
        _uiState.update {
            it.copy(
                role = LiveRole.VIEWER,
                isLiveActive = true,
                mode = parsed.roomType,
                viewerHalfMode = false,
                activeStream = parsed,
                title = parsed.title,
                welcomeMessage = parsed.welcomeMessage.orEmpty(),
                togetherSlots = parsed.togetherSlots,
                hostDisplayName = parsed.hostDisplayName,
                hostUsername = parsed.hostUsername,
                hostAvatarUrl = parsed.hostAvatarUrl,
                myUserId = myUid,
                viewerCount = parsed.viewerCount,
                likesCount = parsed.likesCount,
                roomsPartner = if (!parsed.partnerStreamId.isNullOrBlank()) {
                    RoomsPartner(
                        streamId = parsed.partnerStreamId,
                        userId = parsed.partnerUserId.orEmpty(),
                        displayName = parsed.partnerDisplayName ?: "Partner",
                        avatarUrl = parsed.partnerAvatarUrl
                    )
                } else null
            )
        }

        val sessionEpoch = sessionGuard.begin()
        connectViewerToStream(parsed, myUid, myName, myHandle, sessionEpoch)
        loadRecommendedStreams(parsed.id)
        refreshWalletBalance()
        loadFollowState(myUid, parsed.userId)
        startViewerLivenessWatchdog(parsed.id, sessionEpoch)
    }

    fun refreshWalletBalance() {
        val uid = _uiState.value.myUserId.ifBlank { SupabaseClient.currentUserId.orEmpty() }
        if (uid.isBlank() || uid.startsWith("viewer_")) {
            _uiState.update { it.copy(walletBalance = 0.0, walletLoaded = true) }
            return
        }
        viewModelScope.launch {
            val bal = supabase.fetchWalletBalance(uid)
            _uiState.update { it.copy(walletBalance = bal, walletLoaded = true) }
        }
    }

    private fun loadFollowState(myUid: String, hostUid: String) {
        if (myUid.isBlank() || hostUid.isBlank() || myUid == hostUid || myUid.startsWith("viewer_")) {
            _uiState.update { it.copy(isFollowingHost = false) }
            return
        }
        viewModelScope.launch {
            val following = supabase.checkIsFollowing(myUid, hostUid)
            _uiState.update { it.copy(isFollowingHost = following) }
        }
    }

    fun toggleFollowHost() {
        val st = _uiState.value
        val hostUid = st.activeStream?.userId.orEmpty()
        if (st.followLoading || hostUid.isBlank()) return
        if (st.myUserId.isBlank() || st.myUserId.startsWith("viewer_")) {
            _uiState.update { it.copy(toastMessage = "Please sign in to follow creators.") }
            return
        }
        if (st.myUserId == hostUid) return
        val prev = st.isFollowingHost
        _uiState.update { it.copy(followLoading = true, isFollowingHost = !prev) }
        viewModelScope.launch {
            val updated = supabase.toggleFollow(st.myUserId, hostUid, prev)
            _uiState.update {
                it.copy(
                    followLoading = false,
                    isFollowingHost = updated,
                    toastMessage = if (updated && !prev) "Following ${st.hostDisplayName}" else if (!updated && prev) "Unfollowed ${st.hostDisplayName}" else null
                )
            }
        }
    }

    private fun handleStreamEndedByHost(streamId: String) {
        val cur = _uiState.value
        if (cur.role != LiveRole.VIEWER) return
        if (cur.activeStream?.id != streamId) return
        if (cur.streamEndedByHostNotice) return
        viewerWatchdogJob?.cancel()
        primaryConnectionSeq.incrementAndGet()
        roomsConnectionSeq.incrementAndGet()
        agoraController.leavePrimaryChannel()
        agoraController.leaveSecondaryChannel()
        realtimeSession?.close()
        realtimeSession = null
        _uiState.update {
            it.copy(
                streamEndedByHostNotice = true,
                viewerHalfMode = true,
                viewerHalfCommentsOpen = false,
                statusBanner = null,
                toastMessage = null,
                insufficientCoinsRequired = null
            )
        }
        loadRecommendedStreams(streamId)
    }

    private fun startViewerLivenessWatchdog(streamId: String, sessionEpoch: Long) {
        viewerWatchdogJob?.cancel()
        viewerWatchdogJob = viewModelScope.launch {
            // Immediate DB check so tapping an already-ended ghost card never spins forever
            val aliveNow = supabase.isStreamStillLive(streamId)
            if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@launch
            if (!aliveNow && agoraState.value.remotePrimaryUids.isEmpty()) {
                handleStreamEndedByHost(streamId)
                return@launch
            }

            var hostWasSeen = agoraState.value.remotePrimaryUids.isNotEmpty()
            var emptyTicks = 0
            var elapsedMs = 0L

            // Continuous liveness monitor: reacts within ~1.5s when host drops offline,
            // plus periodic DB verification every 6s so viewers are never stuck spinning on "Loading..."
            while (sessionGuard.isCurrent(sessionEpoch) &&
                _uiState.value.activeStream?.id == streamId &&
                !_uiState.value.streamEndedByHostNotice
            ) {
                delay(1500L)
                elapsedMs += 1500L
                if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@launch

                val hasRemote = agoraState.value.remotePrimaryUids.isNotEmpty()
                if (hasRemote) {
                    hostWasSeen = true
                    emptyTicks = 0
                } else {
                    emptyTicks += 1
                }

                // If host was live and disappeared, check DB immediately; otherwise check every 6s
                val shouldCheckDb = (hostWasSeen && !hasRemote) || (elapsedMs % 6000L == 0L)
                if (shouldCheckDb) {
                    val stillLive = supabase.isStreamStillLive(streamId)
                    if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@launch
                    if (!stillLive) {
                        handleStreamEndedByHost(streamId)
                        return@launch
                    }
                }

                // If no media has ever arrived for 18s (12 ticks) or host stayed gone for 9s (6 ticks), treat as ended
                if ((!hostWasSeen && emptyTicks >= 12) || (hostWasSeen && emptyTicks >= 6)) {
                    val stillLive = supabase.isStreamStillLive(streamId)
                    if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@launch
                    if (!stillLive || emptyTicks >= 14) {
                        handleStreamEndedByHost(streamId)
                        return@launch
                    }
                }
            }
        }
    }

    private fun connectViewerToStream(
        stream: LiveStreamRecord,
        myUid: String,
        myName: String,
        myHandle: String,
        sessionEpoch: Long
    ) {
        if (!sessionGuard.isCurrent(sessionEpoch)) return
        val connectionAttempt = primaryConnectionSeq.incrementAndGet()
        realtimeSession?.close()
        realtimeSession = null
        roomsConnectionSeq.incrementAndGet()
        agoraController.leaveSecondaryChannel()

        val channel = AgoraChannelMath.streamIdToChannel(stream.id)
        val agoraUid = AgoraChannelMath.userIdToAgoraUid(myUid)

        viewModelScope.launch {
            _uiState.update { it.copy(statusBanner = "Loading...") }
            val tk = supabase.fetchAgoraToken(channel, "subscriber", agoraUid)
            if (!sessionGuard.isCurrent(sessionEpoch) ||
                primaryConnectionSeq.get() != connectionAttempt ||
                _uiState.value.activeStream?.id != stream.id
            ) return@launch
            if (tk.ok) {
                agoraController.joinPrimaryChannel(
                    appId = tk.appId,
                    token = tk.token,
                    channelName = channel,
                    uid = agoraUid,
                    isBroadcaster = false,
                    forceRejoin = true
                )
                _uiState.update { it.copy(statusBanner = null) }
            } else {
                _uiState.update { it.copy(statusBanner = tk.error ?: "Could not connect to live video.") }
            }

            // If watching a paired Rooms stream, also subscribe to partner's Agora channel
            if (stream.roomType == LiveMode.ROOMS && !stream.partnerStreamId.isNullOrBlank()) {
                subscribeToPartnerChannel(stream.partnerStreamId, sessionEpoch)
            }
        }

        // Hydrate any persisted/cached comments right away so returning viewers see prior chat
        viewModelScope.launch {
            val savedComments = supabase.fetchStreamComments(stream.id)
            if (savedComments.isNotEmpty() && sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == stream.id) {
                mergeComments(savedComments)
            }
        }

        openRealtime(
            streamId = stream.id,
            myUserId = myUid,
            myDisplayName = myName,
            myUsername = myHandle,
            myAvatarUrl = null,
            isHost = false,
            isRoomsMode = stream.roomType == LiveMode.ROOMS,
            sessionEpoch = sessionEpoch
        )
    }

    fun switchViewerStream(nextStream: LiveStreamRecord) {
        val st = _uiState.value
        if (st.role != LiveRole.VIEWER || !st.isLiveActive) return
        val myName = SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
        val myHandle = SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "viewer"
        val sessionEpoch = sessionGuard.begin()
        roomsConnectionSeq.incrementAndGet()
        if (st.viewerJoinedSeat) {
            realtimeSession?.sendBroadcast(
                event = "together_guest_left",
                payload = JSONObject().put("user_id", st.myUserId)
            )
        } else if (st.pendingTogetherSeatInvite || st.joiningTogetherSeat) {
            realtimeSession?.sendBroadcast(
                event = "together_invite_declined",
                payload = JSONObject().put("user_id", st.myUserId)
            )
        }
        realtimeSession?.close()
        realtimeSession = null
        _uiState.update {
            it.copy(
                activeStream = nextStream,
                mode = nextStream.roomType,
                viewerHalfMode = false,
                viewerHalfCommentsOpen = false,
                title = nextStream.title,
                welcomeMessage = nextStream.welcomeMessage.orEmpty(),
                togetherSlots = nextStream.togetherSlots,
                hostDisplayName = nextStream.hostDisplayName,
                hostUsername = nextStream.hostUsername,
                hostAvatarUrl = nextStream.hostAvatarUrl,
                viewerCount = nextStream.viewerCount,
                likesCount = nextStream.likesCount,
                chatMessages = emptyList(),
                activePoll = null,
                questions = emptyList(),
                togetherGuests = emptyList(),
                togetherInvitedUserIds = emptySet(),
                viewerJoinedSeat = false,
                pendingTogetherSeatInvite = false,
                joiningTogetherSeat = false,
                streamEndedByHostNotice = false,
                isFollowingHost = false,
                likeComboCount = 0,
                likeComboVisible = false,
                roomsPartner = if (!nextStream.partnerStreamId.isNullOrBlank()) {
                    RoomsPartner(
                        streamId = nextStream.partnerStreamId,
                        userId = nextStream.partnerUserId.orEmpty(),
                        displayName = nextStream.partnerDisplayName ?: "Partner",
                        avatarUrl = nextStream.partnerAvatarUrl
                    )
                } else null
            )
        }
        connectViewerToStream(nextStream, st.myUserId, myName, myHandle, sessionEpoch)
        loadRecommendedStreams(nextStream.id)
        loadFollowState(st.myUserId, nextStream.userId)
        startViewerLivenessWatchdog(nextStream.id, sessionEpoch)
    }

    private fun loadRecommendedStreams(excludeId: String) {
        val sessionEpoch = sessionGuard.current()
        viewModelScope.launch {
            val state = _uiState.value
            val streams = supabase.fetchActiveStreams(excludeStreamId = excludeId)
            val followedHosts = supabase.fetchFollowedHostIds(state.myUserId)
            val rankedStreams = streams.sortedWith(
                compareByDescending<LiveStreamRecord> { it.userId in followedHosts }
                    .thenByDescending { it.viewerCount }
                    .thenByDescending { it.updatedAtMs }
            )
            if (sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == excludeId) {
                _uiState.update { it.copy(recommendedStreams = rankedStreams) }
            }
        }
    }

    fun onPermissionsResult(granted: Boolean) {
        _uiState.update { it.copy(permissionsGranted = granted) }
        if (granted && _uiState.value.role == LiveRole.HOST && _uiState.value.isLiveActive) {
            agoraController.startLocalPreview(agoraState.value.isFrontCamera)
        }
    }

    fun selectMode(mode: LiveMode) {
        if (mode == LiveMode.TOGETHER) {
            _uiState.update { it.copy(toastMessage = "This feature is currently locked and still in production. It will be available in a future update.") }
            return
        }
        _uiState.update { it.copy(mode = mode, setupStep = 2, statusBanner = null, toastMessage = null) }
    }

    fun setSetupStep(step: Int) {
        _uiState.update { it.copy(setupStep = step.coerceIn(1, 3), statusBanner = null) }
    }

    fun updateTitle(value: String) {
        _uiState.update { it.copy(title = value.take(75)) }
    }

    fun updateWelcomeMessage(value: String) {
        _uiState.update { it.copy(welcomeMessage = value.take(160)) }
    }

    fun setCoverUri(uri: Uri?) {
        _uiState.update { it.copy(coverUri = uri) }
    }

    fun setTogetherSlots(slots: Int) {
        _uiState.update { it.copy(togetherSlots = slots.coerceIn(3, 10)) }
    }

    fun setGiftCategory(cat: String) {
        _uiState.update { it.copy(selectedGiftCategory = cat) }
    }

    fun toggleGiftGoal(gift: LiveGiftItem) {
        _uiState.update { st ->
            val existingIdx = st.giftGoals.indexOfFirst { it.gift.id == gift.id }
            val updated = if (existingIdx >= 0) {
                st.giftGoals.toMutableList().apply {
                    val cur = this[existingIdx]
                    this[existingIdx] = cur.copy(target = cur.target + 1)
                }
            } else if (st.giftGoals.size < 3) {
                st.giftGoals + LiveGiftGoal(gift = gift, target = 1)
            } else {
                st.giftGoals
            }
            st.copy(giftGoals = updated)
        }
    }

    fun removeGiftGoal(giftId: String) {
        _uiState.update { st ->
            st.copy(giftGoals = st.giftGoals.filterNot { it.gift.id == giftId })
        }
    }

    fun startBroadcast(skipGoals: Boolean = false) {
        val st = _uiState.value
        if (st.isStarting || st.isLiveActive) return
        if (st.mode == LiveMode.TOGETHER) {
            _uiState.update { it.copy(toastMessage = "This feature is currently locked and still in production. It will be available in a future update.") }
            return
        }
        if (st.myUserId.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Please sign in first to go live.") }
            return
        }
        if (skipGoals) {
            _uiState.update { it.copy(giftGoals = emptyList()) }
        }
        val sessionEpoch = sessionGuard.begin()
        _uiState.update { it.copy(isStarting = true, statusBanner = "Starting camera & live room...") }

        // 1. Open native Agora camera preview immediately
        agoraController.startLocalPreview(agoraState.value.isFrontCamera)

        viewModelScope.launch {
            var createdRecord: LiveStreamRecord? = null
            try {
                val tempId = UUID.randomUUID().toString()
                val uploadedCover = st.coverUri?.let { uri ->
                    supabase.uploadCoverPhoto(tempId, uri)
                }
                if (!sessionGuard.isCurrent(sessionEpoch)) return@launch
                val record = supabase.createLiveStream(
                    userId = st.myUserId,
                    displayName = st.hostDisplayName,
                    username = st.hostUsername,
                    avatarUrl = st.hostAvatarUrl,
                    title = st.title,
                    welcomeMessage = st.welcomeMessage,
                    mode = st.mode,
                    togetherSlots = st.togetherSlots,
                    coverUrl = uploadedCover
                )
                createdRecord = record
                if (!sessionGuard.isCurrent(sessionEpoch)) {
                    supabase.endLiveStream(record.id)
                    return@launch
                }

                // 2. Fetch signed Agora publisher token from Supabase Edge Function & join channel
                val channel = AgoraChannelMath.streamIdToChannel(record.id)
                val myAgoraUid = AgoraChannelMath.userIdToAgoraUid(st.myUserId)
                val tk = supabase.fetchAgoraToken(channel, "publisher", myAgoraUid)
                if (!sessionGuard.isCurrent(sessionEpoch)) {
                    supabase.endLiveStream(record.id)
                    return@launch
                }
                if (!tk.ok) {
                    rollbackFailedStart(
                        sessionEpoch,
                        record,
                        tk.error ?: "Agora token server unavailable. Check Supabase agora-token."
                    )
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        isStarting = false,
                        isLiveActive = true,
                        activeStream = record,
                        uploadedCoverUrl = uploadedCover,
                        roomsSearching = st.mode == LiveMode.ROOMS && st.roomsPartner == null,
                        statusBanner = "Joining Agora live channel..."
                    )
                }
                startTimer(sessionEpoch)

                agoraController.joinPrimaryChannel(
                    appId = tk.appId,
                    token = tk.token,
                    channelName = channel,
                    uid = myAgoraUid,
                    isBroadcaster = true
                )
                _uiState.update { it.copy(statusBanner = null) }

                // 3. Open Supabase Realtime channel for chat, gifts, likes, presence, Rooms & Together
                openRealtime(
                    streamId = record.id,
                    myUserId = st.myUserId,
                    myDisplayName = st.hostDisplayName,
                    myUsername = st.hostUsername,
                    myAvatarUrl = st.hostAvatarUrl,
                    isHost = true,
                    isRoomsMode = st.mode == LiveMode.ROOMS,
                    sessionEpoch = sessionEpoch
                )

                // Start global presence + periodic heartbeat loop so all viewers & Live feed discover this stream immediately
                startGlobalLiveHeartbeatLoop(record, sessionEpoch)

                // If Rooms mode, start auto-pairing loop
                if (st.mode == LiveMode.ROOMS) {
                    val existingPartner = _uiState.value.roomsPartner
                    if (existingPartner != null) {
                        subscribeToPartnerChannel(existingPartner.streamId, sessionEpoch)
                    } else {
                        startRoomsAutoMatchLoop(record, sessionEpoch)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "startBroadcast error", e)
                if (!sessionGuard.isCurrent(sessionEpoch)) {
                    createdRecord?.let { supabase.endLiveStream(it.id) }
                    return@launch
                }
                rollbackFailedStart(
                    sessionEpoch,
                    createdRecord,
                    "Could not start broadcast: ${e.message ?: "Please try again."}"
                )
            }
        }
    }

    private suspend fun rollbackFailedStart(
        sessionEpoch: Long,
        record: LiveStreamRecord?,
        error: String
    ) {
        if (!sessionGuard.isCurrent(sessionEpoch)) return
        record?.let { supabase.endLiveStream(it.id) }
        if (!sessionGuard.end()) return
        roomsConnectionSeq.incrementAndGet()
        timerJob?.cancel()
        roomsPollJob?.cancel()
        globalHeartbeatJob?.cancel()
        val session = realtimeSession
        if (record != null) {
            session?.sendBroadcast(event = "stream_ended", payload = JSONObject().put("streamId", record.id))
            session?.sendBroadcast(
                topic = session.globalTopic,
                event = "stream_ended",
                payload = JSONObject().put("streamId", record.id)
            )
        }
        session?.close()
        realtimeSession = null
        agoraController.release()
        _uiState.update {
            it.copy(
                isStarting = false,
                isLiveActive = false,
                activeStream = null,
                roomsSearching = false,
                statusBanner = error,
                toastMessage = error
            )
        }
    }

    private fun startTimer(sessionEpoch: Long) {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (sessionGuard.isCurrent(sessionEpoch) && _uiState.value.isLiveActive) {
                delay(1000L)
                if (sessionGuard.isCurrent(sessionEpoch) && _uiState.value.isLiveActive) {
                    _uiState.update { it.copy(elapsedSeconds = it.elapsedSeconds + 1) }
                }
            }
        }
    }

    private fun startRoomsAutoMatchLoop(myStream: LiveStreamRecord, sessionEpoch: Long) {
        roomsPollJob?.cancel()
        roomsPollJob = viewModelScope.launch {
            while (sessionGuard.isCurrent(sessionEpoch) &&
                _uiState.value.isLiveActive &&
                _uiState.value.activeStream?.id == myStream.id &&
                _uiState.value.mode == LiveMode.ROOMS
            ) {
                if (_uiState.value.roomsPartner == null) {
                    _uiState.update { it.copy(roomsSearching = true) }
                    val candidates = supabase.fetchActiveStreams(excludeStreamId = myStream.id)
                        .filter { it.roomType == LiveMode.ROOMS && it.userId != myStream.userId }
                    if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != myStream.id) return@launch
                    val picked = candidates.firstOrNull()
                    val session = realtimeSession
                    if (picked != null && session != null) {
                        session.sendBroadcast(
                            topic = session.roomsTopic,
                            event = "room_offer",
                            payload = JSONObject().apply {
                                put("toStreamId", picked.id)
                                put("fromStreamId", myStream.id)
                                put("fromUserId", myStream.userId)
                                put("fromDisplayName", myStream.hostDisplayName)
                                put("fromUsername", myStream.hostUsername)
                                put("fromAvatarUrl", myStream.hostAvatarUrl ?: JSONObject.NULL)
                                put("fromTitle", myStream.title)
                            }
                        )
                    }
                }
                delay(3500L)
            }
        }
    }

    fun nextRoomsPartner() {
        val st = _uiState.value
        if (st.role != LiveRole.HOST || st.mode != LiveMode.ROOMS || !st.isLiveActive) return
        val curPartner = st.roomsPartner
        val myStream = st.activeStream ?: return
        if (curPartner != null) {
            val session = realtimeSession
            session?.sendBroadcast(
                topic = session.roomsTopic,
                event = "room_unpair",
                payload = JSONObject().apply {
                    put("toStreamId", curPartner.streamId)
                    put("fromStreamId", myStream.id)
                }
            )
        }
        roomsConnectionSeq.incrementAndGet()
        agoraController.leaveSecondaryChannel()
        viewModelScope.launch { supabase.updateStreamRoomsPartner(myStream.id, null) }
        _uiState.update { it.copy(roomsPartner = null, roomsSearching = true, toastMessage = "Searching for next creator...") }
    }

    private fun subscribeToPartnerChannel(partnerStreamId: String, sessionEpoch: Long = sessionGuard.current()) {
        if (partnerStreamId.isBlank() || !sessionGuard.isCurrent(sessionEpoch)) return
        val requestSeq = roomsConnectionSeq.incrementAndGet()
        val ownStreamId = _uiState.value.activeStream?.id.orEmpty()
        viewModelScope.launch {
            val partnerChannel = AgoraChannelMath.streamIdToChannel(partnerStreamId)
            val subUid = AgoraChannelMath.userIdToAgoraUid("p_${_uiState.value.myUserId}")
            val tk = supabase.fetchAgoraToken(partnerChannel, "subscriber", subUid)
            if (tk.ok && sessionGuard.isCurrent(sessionEpoch) &&
                roomsConnectionSeq.get() == requestSeq &&
                _uiState.value.activeStream?.id == ownStreamId &&
                _uiState.value.roomsPartner?.streamId == partnerStreamId
            ) {
                agoraController.joinSecondaryChannel(tk.appId, tk.token, partnerChannel, subUid) {
                    sessionGuard.isCurrent(sessionEpoch) &&
                        roomsConnectionSeq.get() == requestSeq &&
                        _uiState.value.activeStream?.id == ownStreamId &&
                        _uiState.value.roomsPartner?.streamId == partnerStreamId
                }
            }
        }
    }

    private fun buildGlobalStreamPayload(record: LiveStreamRecord): JSONObject {
        val st = _uiState.value
        val profileObj = JSONObject().apply {
            put("id", record.userId)
            put("user_id", record.userId)
            put("display_name", st.hostDisplayName.ifBlank { record.hostDisplayName })
            put("username", st.hostUsername.ifBlank { record.hostUsername })
            put("avatar_url", (st.hostAvatarUrl ?: record.hostAvatarUrl) ?: JSONObject.NULL)
        }
        return JSONObject().apply {
            put("id", record.id)
            put("user_id", record.userId)
            put("title", st.title.ifBlank { record.title })
            put("description", "")
            put("stream_key", record.streamKey)
            put("playback_url", "agora://${AgoraChannelMath.streamIdToChannel(record.id)}")
            put("thumbnail_url", (record.thumbnailUrl ?: st.hostAvatarUrl ?: record.hostAvatarUrl) ?: JSONObject.NULL)
            put("welcome_message", st.welcomeMessage.ifBlank { record.welcomeMessage ?: "" })
            put("room_type", record.roomType.wireValue)
            put("together_slots", record.togetherSlots)
            put("is_live", true)
            put("status", "live")
            put("viewer_count", maxOf(1, st.viewerCount))
            put("likes_count", st.likesCount)
            put("coins_received", st.coinsReceived)
            put("profiles", profileObj)
            put("host_profile", profileObj)
        }
    }

    private fun announceLiveOnGlobalTopic(record: LiveStreamRecord, isInitial: Boolean) {
        val session = realtimeSession ?: return
        val payload = buildGlobalStreamPayload(record)
        session.trackGlobalPresence(payload)
        if (isInitial) {
            session.sendBroadcast(
                topic = session.globalTopic,
                event = "stream_started",
                payload = payload
            )
        }
        val heartbeatPayload = JSONObject(payload.toString()).apply {
            put("streamId", record.id)
            put("timestamp", System.currentTimeMillis())
        }
        session.sendBroadcast(
            topic = session.globalTopic,
            event = "stream_heartbeat",
            payload = heartbeatPayload
        )
    }

    private fun startGlobalLiveHeartbeatLoop(record: LiveStreamRecord, sessionEpoch: Long) {
        globalHeartbeatJob?.cancel()
        globalHeartbeatJob = viewModelScope.launch {
            delay(1500L)
            var tick = 0
            while (sessionGuard.isCurrent(sessionEpoch) &&
                _uiState.value.isLiveActive &&
                _uiState.value.role == LiveRole.HOST &&
                _uiState.value.activeStream?.id == record.id
            ) {
                announceLiveOnGlobalTopic(record, isInitial = false)
                // Keep DB `updated_at`, `viewer_count`, and `likes_count` fresh so live feed never treats active hosts as stale
                if (tick % 2 == 0) {
                    val cur = _uiState.value
                    supabase.touchStreamHeartbeat(record.id, cur.viewerCount, cur.likesCount)
                }
                tick++
                delay(8000L)
            }
        }
    }

    private fun openRealtime(
        streamId: String,
        myUserId: String,
        myDisplayName: String,
        myUsername: String,
        myAvatarUrl: String?,
        isHost: Boolean,
        isRoomsMode: Boolean,
        sessionEpoch: Long
    ) {
        realtimeSession?.close()
        realtimeSession = supabase.openRealtimeSession(
            streamId = streamId,
            myUserId = myUserId,
            myDisplayName = myDisplayName,
            myUsername = myUsername,
            myAvatarUrl = myAvatarUrl,
            isHost = isHost,
            isRoomsMode = isRoomsMode,
            onBroadcast = { topic, event, payload ->
                if (sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == streamId) {
                    handleRealtimeEvent(topic, event, payload)
                }
            },
            onPresenceCount = { count ->
                if (sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == streamId) {
                    _uiState.update { it.copy(viewerCount = maxOf(1, count)) }
                }
            },
            onGlobalTopicJoined = {
                if (isHost && sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == streamId) {
                    val rec = _uiState.value.activeStream
                    if (rec != null) {
                        announceLiveOnGlobalTopic(rec, isInitial = true)
                    }
                }
            },
            onStreamTopicJoined = {
                if (!isHost && sessionGuard.isCurrent(sessionEpoch) && _uiState.value.activeStream?.id == streamId) {
                    realtimeSession?.sendBroadcast(
                        event = "comment_history_request",
                        payload = JSONObject().put("requester_id", myUserId)
                    )
                }
            }
        )
    }

    private fun handleRealtimeEvent(topic: String, event: String, payload: JSONObject) {
        val st = _uiState.value
        val myStreamId = st.activeStream?.id.orEmpty()
        when (event) {
            "comment", "chat", "message" -> {
                val text = payload.optString("text").ifBlank { payload.optString("message") }
                if (text.isBlank()) return
                val ts = parseCommentTimestamp(payload.optString("created_at"))
                    .takeIf { it > 0L } ?: System.currentTimeMillis()
                val msg = LiveChatMessage(
                    id = payload.optString("id").ifBlank { UUID.randomUUID().toString() },
                    userId = payload.optString("user_id"),
                    displayName = payload.optString("display_name", "Viewer"),
                    username = payload.optString("username"),
                    avatarUrl = payload.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                    text = text,
                    timestampMs = ts
                )
                appendChat(msg)
                if (myStreamId.isNotBlank()) {
                    viewModelScope.launch { supabase.saveStreamComment(myStreamId, msg) }
                }
            }
            "comment_history_request" -> {
                if (st.role == LiveRole.HOST && st.chatMessages.isNotEmpty()) {
                    val arr = org.json.JSONArray()
                    for (m in st.chatMessages.filterNot { it.isSystem }.takeLast(50)) {
                        arr.put(
                            JSONObject().apply {
                                put("id", m.id)
                                put("user_id", m.userId)
                                put("display_name", m.displayName)
                                put("username", m.username)
                                put("avatar_url", m.avatarUrl ?: JSONObject.NULL)
                                put("text", m.text)
                                put("ts", m.timestampMs)
                            }
                        )
                    }
                    if (arr.length() > 0) {
                        realtimeSession?.sendBroadcast(
                            event = "comment_history_sync",
                            payload = JSONObject().put("messages", arr)
                        )
                    }
                }
            }
            "comment_history_sync" -> {
                val arr = payload.optJSONArray("messages") ?: return
                val list = ArrayList<LiveChatMessage>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val text = o.optString("text").ifBlank { o.optString("message") }
                    if (text.isBlank()) continue
                    val ts = o.optLong("ts", 0L).takeIf { it > 0L }
                        ?: parseCommentTimestamp(o.optString("created_at")).takeIf { it > 0L }
                        ?: System.currentTimeMillis()
                    list.add(
                        LiveChatMessage(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            userId = o.optString("user_id"),
                            displayName = o.optString("display_name", "Viewer"),
                            username = o.optString("username"),
                            avatarUrl = o.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                            text = text,
                            timestampMs = ts
                        )
                    )
                }
                if (list.isNotEmpty()) {
                    mergeComments(list)
                }
            }
            "like" -> {
                val added = maxOf(1, payload.optInt("added", 1))
                val reportedCount = payload.optInt("count", 0)
                _uiState.update { cur ->
                    val nextLikes = if (reportedCount > 0) {
                        maxOf(cur.likesCount + added, reportedCount)
                    } else {
                        cur.likesCount + added
                    }
                    cur.copy(likesCount = nextLikes)
                }
                spawnFloatingHeartBurst(minOf(added, 3))
            }
            "gift" -> {
                val sender = payload.optString("display_name", "Supporter")
                val giftObj = payload.optJSONObject("gift")
                val gName = giftObj?.optString("name") ?: payload.optString("gift_name", "Gift")
                val gEmoji = giftObj?.optString("icon") ?: payload.optString("gift_emoji", "\uD83C\uDF81")
                val gCoins = giftObj?.optInt("cost_coins") ?: payload.optInt("coins", 1)
                _uiState.update { cur ->
                    val updatedGoals = cur.giftGoals.map { goal ->
                        if (goal.gift.name.equals(gName, ignoreCase = true)) {
                            goal.copy(current = goal.current + 1)
                        } else goal
                    }
                    cur.copy(coinsReceived = cur.coinsReceived + gCoins, giftGoals = updatedGoals)
                }
                appendChat(
                    LiveChatMessage(
                        id = UUID.randomUUID().toString(),
                        userId = payload.optString("user_id"),
                        displayName = sender,
                        text = "sent $gName",
                        giftEmoji = gEmoji,
                        giftName = gName,
                        giftCoins = gCoins
                    )
                )
            }
            "poll_update" -> {
                val q = payload.optString("question")
                val optsArr = payload.optJSONArray("options")
                if (q.isNotBlank() && optsArr != null && optsArr.length() >= 2) {
                    val opts = (0 until optsArr.length()).map { optsArr.optString(it) }
                    _uiState.update {
                        it.copy(
                            activePoll = LivePoll(
                                id = payload.optString("id", UUID.randomUUID().toString()),
                                question = q,
                                options = opts
                            )
                        )
                    }
                } else {
                    _uiState.update { it.copy(activePoll = null) }
                }
            }
            "poll_vote" -> {
                val idx = payload.optInt("optionIndex", -1)
                if (idx >= 0) {
                    _uiState.update { cur ->
                        val poll = cur.activePoll ?: return@update cur
                        val nextVotes = poll.votes.toMutableMap()
                        nextVotes[idx] = (nextVotes[idx] ?: 0) + 1
                        cur.copy(activePoll = poll.copy(votes = nextVotes))
                    }
                }
            }
            "qa_question" -> {
                val qText = payload.optString("question")
                if (qText.isNotBlank()) {
                    val q = LiveQuestion(
                        id = payload.optString("id", UUID.randomUUID().toString()),
                        userId = payload.optString("user_id"),
                        displayName = payload.optString("display_name", "Viewer"),
                        question = qText
                    )
                    _uiState.update { it.copy(questions = (listOf(q) + it.questions).take(30)) }
                }
            }
            "together_join_request" -> {
                val uId = payload.optString("user_id")
                if (uId.isBlank() || st.role != LiveRole.HOST || st.mode != LiveMode.TOGETHER || !st.isLiveActive) return
                if (payload.optBoolean("cancel", false)) {
                    _uiState.update { cur -> cur.copy(togetherRequests = cur.togetherRequests.filterNot { it.userId == uId }) }
                } else {
                    val req = TogetherJoinRequest(
                        userId = uId,
                        displayName = payload.optString("display_name", "Viewer"),
                        username = payload.optString("username"),
                        avatarUrl = payload.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                    )
                    _uiState.update { cur ->
                        if (cur.togetherRequests.any { it.userId == uId }) cur
                        else cur.copy(
                            togetherRequests = listOf(req) + cur.togetherRequests,
                            toastMessage = "${req.displayName} requested to join Together!"
                        )
                    }
                }
            }
            "together_invite_accept" -> {
                val targetId = payload.optString("user_id")
                if (targetId.isBlank()) return
                if (st.role == LiveRole.VIEWER && targetId == st.myUserId && !st.viewerJoinedSeat) {
                    if (st.mode != LiveMode.TOGETHER || st.joiningTogetherSeat || st.pendingTogetherSeatInvite) return
                    if (canPromoteTogetherGuest(invitationAccepted = true, mediaPermissionsGranted = st.permissionsGranted)) {
                        promoteViewerToTogetherGuest()
                    } else {
                        _uiState.update {
                            it.copy(
                                pendingTogetherSeatInvite = true,
                                toastMessage = "Allow camera and microphone access to join the live stage."
                            )
                        }
                    }
                }
                if (st.role == LiveRole.HOST) {
                    _uiState.update { cur ->
                        cur.copy(togetherRequests = cur.togetherRequests.filterNot { it.userId == targetId })
                    }
                }
            }
            "together_guest_joined" -> {
                val targetId = payload.optString("user_id")
                if (targetId.isBlank()) return
                val guest = TogetherGuest(
                    userId = targetId,
                    displayName = payload.optString("display_name", "Guest"),
                    username = payload.optString("username"),
                    avatarUrl = payload.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                    agoraUid = AgoraChannelMath.userIdToAgoraUid(targetId),
                    camOn = true,
                    micOn = true
                )
                _uiState.update { cur ->
                    val alreadyJoined = cur.togetherGuests.any { it.userId == targetId }
                    val reserved = cur.togetherInvitedUserIds.contains(targetId)
                    val hasCapacity = canAdmitTogetherGuest(
                        activeGuestCount = cur.togetherGuests.size,
                        pendingInviteCount = cur.togetherInvitedUserIds.size,
                        guestLimit = cur.togetherSlots,
                        alreadyReserved = reserved
                    )
                    cur.copy(
                        togetherGuests = if (alreadyJoined) cur.togetherGuests
                        else if (hasCapacity) cur.togetherGuests + guest
                        else cur.togetherGuests,
                        togetherInvitedUserIds = cur.togetherInvitedUserIds - targetId,
                        togetherRequests = cur.togetherRequests.filterNot { it.userId == targetId }
                    )
                }
            }
            "together_invite_declined" -> {
                val targetId = payload.optString("user_id")
                if (targetId.isNotBlank()) {
                    _uiState.update { cur -> cur.copy(togetherInvitedUserIds = cur.togetherInvitedUserIds - targetId) }
                }
            }
            "together_guest_left" -> {
                val targetId = payload.optString("user_id")
                if (targetId.isNotBlank()) {
                    _uiState.update { cur ->
                        cur.copy(
                            togetherGuests = cur.togetherGuests.filterNot { it.userId == targetId },
                            togetherInvitedUserIds = cur.togetherInvitedUserIds - targetId
                        )
                    }
                }
            }
            "room_offer" -> {
                if (st.role == LiveRole.HOST && st.mode == LiveMode.ROOMS &&
                    payload.optString("toStreamId") == myStreamId && st.roomsPartner == null
                ) {
                    val partner = RoomsPartner(
                        streamId = payload.optString("fromStreamId"),
                        userId = payload.optString("fromUserId"),
                        displayName = payload.optString("fromDisplayName").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                            ?: payload.optString("fromUsername").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                            ?: "Loading...",
                        username = payload.optString("fromUsername"),
                        avatarUrl = payload.optString("fromAvatarUrl").takeIf { it.isNotBlank() && it != "null" },
                        title = payload.optString("fromTitle")
                    )
                    if (partner.streamId.isNotBlank()) {
                        _uiState.update { it.copy(roomsPartner = partner, roomsSearching = false) }
                        subscribeToPartnerChannel(partner.streamId)
                        viewModelScope.launch { supabase.updateStreamRoomsPartner(myStreamId, partner) }
                        val session = realtimeSession
                        session?.sendBroadcast(
                            topic = session.roomsTopic,
                            event = "room_accept",
                            payload = JSONObject().apply {
                                put("toStreamId", partner.streamId)
                                put("fromStreamId", myStreamId)
                                put("fromUserId", st.myUserId)
                                put("fromDisplayName", st.hostDisplayName)
                                put("fromUsername", st.hostUsername)
                                put("fromAvatarUrl", st.hostAvatarUrl ?: JSONObject.NULL)
                                put("fromTitle", st.activeStream?.title.orEmpty())
                            }
                        )
                    }
                }
            }
            "room_accept" -> {
                if (st.role == LiveRole.HOST && st.mode == LiveMode.ROOMS &&
                    payload.optString("toStreamId") == myStreamId && st.roomsPartner == null
                ) {
                    val partner = RoomsPartner(
                        streamId = payload.optString("fromStreamId"),
                        userId = payload.optString("fromUserId"),
                        displayName = payload.optString("fromDisplayName").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                            ?: payload.optString("fromUsername").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                            ?: "Loading...",
                        username = payload.optString("fromUsername"),
                        avatarUrl = payload.optString("fromAvatarUrl").takeIf { it.isNotBlank() && it != "null" },
                        title = payload.optString("fromTitle")
                    )
                    if (partner.streamId.isNotBlank()) {
                        _uiState.update { it.copy(roomsPartner = partner, roomsSearching = false) }
                        subscribeToPartnerChannel(partner.streamId)
                        viewModelScope.launch { supabase.updateStreamRoomsPartner(myStreamId, partner) }
                    }
                }
            }
            "room_unpair" -> {
                if (payload.optString("toStreamId") == myStreamId) {
                    roomsConnectionSeq.incrementAndGet()
                    agoraController.leaveSecondaryChannel()
                    viewModelScope.launch { supabase.updateStreamRoomsPartner(myStreamId, null) }
                    _uiState.update { it.copy(roomsPartner = null, roomsSearching = true) }
                }
            }
            "stream_ended" -> {
                if (st.role == LiveRole.VIEWER && payload.optString("streamId") == myStreamId) {
                    handleStreamEndedByHost(myStreamId)
                }
            }
        }
    }

    private fun promoteViewerToTogetherGuest(invitationAccepted: Boolean = true) {
        val st = _uiState.value
        if (st.role != LiveRole.VIEWER || st.mode != LiveMode.TOGETHER || st.viewerJoinedSeat || st.joiningTogetherSeat) return
        if (!canPromoteTogetherGuest(invitationAccepted, st.permissionsGranted)) {
            if (invitationAccepted) {
                _uiState.update {
                    it.copy(
                        pendingTogetherSeatInvite = true,
                        toastMessage = "Allow camera and microphone access to join the live stage."
                    )
                }
            }
            return
        }
        val streamId = st.activeStream?.id ?: return
        val sessionEpoch = sessionGuard.current()
        primaryConnectionSeq.incrementAndGet()
        _uiState.update { it.copy(pendingTogetherSeatInvite = false, joiningTogetherSeat = true) }
        viewModelScope.launch {
            val channel = AgoraChannelMath.streamIdToChannel(streamId)
            val myAgoraUid = AgoraChannelMath.userIdToAgoraUid(st.myUserId)
            val tk = supabase.fetchAgoraToken(channel, "publisher", myAgoraUid)
            if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@launch
            if (!tk.ok) {
                _uiState.update {
                    it.copy(joiningTogetherSeat = false, toastMessage = tk.error ?: "Sign in required to join on camera.")
                }
                realtimeSession?.sendBroadcast(
                    event = "together_invite_declined",
                    payload = JSONObject().put("user_id", st.myUserId)
                )
                return@launch
            }
            agoraController.switchRole(
                isBroadcaster = true,
                newToken = tk.token,
                enableCamera = true,
                enableMic = true,
                shouldApply = {
                    sessionGuard.isCurrent(sessionEpoch) &&
                        _uiState.value.activeStream?.id == streamId &&
                        _uiState.value.mode == LiveMode.TOGETHER
                },
                onResult = { success ->
                    if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return@switchRole
                    if (success) {
                        val current = _uiState.value
                        _uiState.update {
                            it.copy(
                                joiningTogetherSeat = false,
                                viewerJoinedSeat = true,
                                toastMessage = "You joined the Together live stage!"
                            )
                        }
                        val session = realtimeSession
                        session?.sendBroadcast(
                            event = "together_guest_joined",
                            payload = JSONObject().apply {
                                put("user_id", current.myUserId)
                                put("display_name", SupabaseClient.currentUserName ?: "Viewer")
                                put("username", SupabaseClient.currentUserHandle ?: "viewer")
                                put("avatar_url", JSONObject.NULL)
                            }
                        )
                    } else {
                        _uiState.update {
                            it.copy(joiningTogetherSeat = false, toastMessage = "Could not join the live stage. Please try again.")
                        }
                        realtimeSession?.sendBroadcast(
                            event = "together_invite_declined",
                            payload = JSONObject().put("user_id", st.myUserId)
                        )
                    }
                }
            )
        }
    }

    fun onTogetherSeatPermissionResult(granted: Boolean) {
        val st = _uiState.value
        if (!st.pendingTogetherSeatInvite) return
        if (!granted) {
            _uiState.update {
                it.copy(
                    pendingTogetherSeatInvite = false,
                    permissionsGranted = false,
                    toastMessage = "Camera and microphone permissions are required to join the live stage."
                )
            }
            realtimeSession?.sendBroadcast(
                event = "together_invite_declined",
                payload = JSONObject().put("user_id", st.myUserId)
            )
            return
        }
        _uiState.update { it.copy(permissionsGranted = true, pendingTogetherSeatInvite = false) }
        promoteViewerToTogetherGuest(invitationAccepted = true)
    }

    fun requestTogetherSeat() {
        val st = _uiState.value
        if (st.role != LiveRole.VIEWER || st.mode != LiveMode.TOGETHER || !st.isLiveActive ||
            st.myUserId.isBlank() || st.viewerJoinedSeat || st.pendingTogetherSeatInvite || st.joiningTogetherSeat
        ) return
        val myName = SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
        val myHandle = SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "viewer"
        realtimeSession?.sendBroadcast(
            event = "together_join_request",
            payload = JSONObject().apply {
                put("user_id", st.myUserId)
                put("display_name", myName)
                put("username", myHandle)
            }
        )
        _uiState.update { it.copy(toastMessage = "Join request sent to host!") }
    }

    fun acceptTogetherRequest(req: TogetherJoinRequest) {
        val st = _uiState.value
        if (st.role != LiveRole.HOST || st.mode != LiveMode.TOGETHER || !st.isLiveActive || req.userId.isBlank()) return
        val streamId = st.activeStream?.id ?: return
        val sessionEpoch = sessionGuard.current()
        val session = realtimeSession ?: return
        while (true) {
            val cur = _uiState.value
            if (!sessionGuard.isCurrent(sessionEpoch) || cur.role != LiveRole.HOST ||
                !cur.isLiveActive || cur.mode != LiveMode.TOGETHER || cur.activeStream?.id != streamId ||
                cur.togetherGuests.any { it.userId == req.userId } || cur.togetherInvitedUserIds.contains(req.userId)
            ) return
            val reservedInvites = reserveTogetherSeat(
                activeGuestIds = cur.togetherGuests.mapTo(mutableSetOf()) { it.userId },
                pendingInviteUserIds = cur.togetherInvitedUserIds,
                guestLimit = cur.togetherSlots,
                userId = req.userId
            )
            val hasCapacity = reservedInvites != null
            val next = if (hasCapacity) {
                cur.copy(
                    togetherRequests = cur.togetherRequests.filterNot { it.userId == req.userId },
                    togetherInvitedUserIds = reservedInvites!!
                )
            } else {
                cur.copy(toastMessage = "All Together seats are full.")
            }
            if (_uiState.compareAndSet(cur, next)) {
                if (!hasCapacity) return
                break
            }
        }
        if (!sessionGuard.isCurrent(sessionEpoch) || _uiState.value.activeStream?.id != streamId) return
        session.sendBroadcast(
            event = "together_invite_accept",
            payload = JSONObject().apply {
                put("user_id", req.userId)
                put("display_name", req.displayName)
                put("username", req.username)
                put("avatar_url", req.avatarUrl ?: JSONObject.NULL)
            }
        )
    }

    fun declineTogetherRequest(userId: String) {
        _uiState.update { cur ->
            cur.copy(togetherRequests = cur.togetherRequests.filterNot { it.userId == userId })
        }
    }

    fun sendChatMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        val st = _uiState.value
        val streamId = st.activeStream?.id.orEmpty()
        val name = if (st.role == LiveRole.HOST) "${st.hostDisplayName} (Host)"
        else SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
        val handle = if (st.role == LiveRole.HOST) st.hostUsername
        else SupabaseClient.currentUserHandle.orEmpty()
        val msg = LiveChatMessage(
            id = "msg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}",
            userId = st.myUserId,
            displayName = name,
            username = handle,
            avatarUrl = if (st.role == LiveRole.HOST) st.hostAvatarUrl else null,
            text = text,
            timestampMs = System.currentTimeMillis()
        )
        appendChat(msg)
        if (streamId.isNotBlank()) {
            viewModelScope.launch {
                supabase.saveStreamComment(streamId, msg)
            }
        }
        val isoNow = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date(msg.timestampMs))
        // Use event="comment" to match the web client on topic stream:<streamId>
        realtimeSession?.sendBroadcast(
            event = "comment",
            payload = JSONObject().apply {
                put("id", msg.id)
                put("stream_id", streamId)
                put("user_id", msg.userId)
                put("username", msg.username)
                put("display_name", msg.displayName)
                put("avatar_url", msg.avatarUrl ?: JSONObject.NULL)
                put("text", msg.text)
                put("created_at", isoNow)
            }
        )
    }

    fun sendLike() {
        val added = LiveLikeMath.likesForCurrentMinute()
        val streamId = _uiState.value.activeStream?.id.orEmpty()
        var nextTotal = 0
        _uiState.update { cur ->
            nextTotal = cur.likesCount + added
            cur.copy(
                likesCount = nextTotal,
                likeComboCount = if (cur.likeComboVisible) cur.likeComboCount + added else added,
                likeComboVisible = true
            )
        }
        hasUnflushedLikes = true
        likeComboHideJob?.cancel()
        likeComboHideJob = viewModelScope.launch {
            delay(1400L)
            _uiState.update { it.copy(likeComboVisible = false, likeComboCount = 0) }
        }
        spawnFloatingHeartBurst(1)
        realtimeSession?.sendBroadcast(
            event = "like",
            payload = JSONObject().apply {
                put("added", added)
                put("count", nextTotal)
            }
        )
        val now = System.currentTimeMillis()
        if (streamId.isNotBlank() && now - lastLikePersistMs > 900L) {
            lastLikePersistMs = now
            hasUnflushedLikes = false
            viewModelScope.launch {
                supabase.persistLikesCount(streamId, nextTotal)
            }
        }
    }

    fun dismissInsufficientCoins() {
        _uiState.update { it.copy(insufficientCoinsRequired = null) }
    }

    fun sendGift(gift: LiveGiftItem) {
        val st = _uiState.value
        if (st.sendingGift) return
        if (st.myUserId.isBlank() || st.myUserId.startsWith("viewer_")) {
            _uiState.update { it.copy(toastMessage = "Sign in to send gifts.") }
            return
        }
        val hostUid = st.activeStream?.userId.orEmpty()
        if (hostUid.isNotBlank() && hostUid == st.myUserId) {
            _uiState.update { it.copy(toastMessage = "You can't send gifts to yourself.") }
            return
        }
        // Fast local pre-check if wallet already loaded (authoritative DB check still runs below)
        if (st.walletLoaded && st.walletBalance < gift.coins.toDouble()) {
            _uiState.update { it.copy(insufficientCoinsRequired = gift.coins) }
            return
        }

        _uiState.update { it.copy(sendingGift = true) }
        viewModelScope.launch {
            val res = supabase.deductCoinsAndCreditHost(
                senderId = st.myUserId,
                hostId = hostUid,
                giftCost = gift.coins,
                giftId = gift.id,
                streamId = st.activeStream?.id
            )
            if (!res.ok) {
                _uiState.update {
                    it.copy(
                        sendingGift = false,
                        walletBalance = res.newBalance,
                        walletLoaded = true,
                        insufficientCoinsRequired = if (res.insufficient) gift.coins else null,
                        toastMessage = if (res.insufficient) null else (res.error ?: "Could not send gift.")
                    )
                }
                return@launch
            }

            val senderName = if (st.role == LiveRole.HOST) st.hostDisplayName
            else SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Supporter"
            _uiState.update { cur ->
                val updatedGoals = cur.giftGoals.map { goal ->
                    if (goal.gift.name.equals(gift.name, ignoreCase = true)) {
                        goal.copy(current = goal.current + 1)
                    } else goal
                }
                cur.copy(
                    sendingGift = false,
                    walletBalance = res.newBalance,
                    walletLoaded = true,
                    coinsReceived = cur.coinsReceived + gift.coins,
                    giftGoals = updatedGoals,
                    toastMessage = "${gift.emoji} Sent ${gift.name}!"
                )
            }
            appendChat(
                LiveChatMessage(
                    id = UUID.randomUUID().toString(),
                    userId = st.myUserId,
                    displayName = senderName,
                    text = "sent ${gift.name}",
                    giftEmoji = gift.emoji,
                    giftName = gift.name,
                    giftCoins = gift.coins
                )
            )
            realtimeSession?.sendBroadcast(
                event = "gift",
                payload = JSONObject().apply {
                    put("user_id", st.myUserId)
                    put("display_name", senderName)
                    put("gift", JSONObject().apply {
                        put("id", gift.id)
                        put("name", gift.name)
                        put("icon", gift.emoji)
                        put("cost_coins", gift.coins)
                    })
                }
            )
        }
    }

    fun createLivePoll(question: String, options: List<String>) {
        val cleanQ = question.trim()
        val cleanOpts = options.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanQ.isEmpty() || cleanOpts.size < 2) return
        val poll = LivePoll(id = UUID.randomUUID().toString(), question = cleanQ, options = cleanOpts)
        _uiState.update { it.copy(activePoll = poll) }
        realtimeSession?.sendBroadcast(
            event = "poll_update",
            payload = JSONObject().apply {
                put("id", poll.id)
                put("question", poll.question)
                val arr = org.json.JSONArray()
                cleanOpts.forEach { arr.put(it) }
                put("options", arr)
            }
        )
    }

    fun closeLivePoll() {
        _uiState.update { it.copy(activePoll = null) }
        realtimeSession?.sendBroadcast(event = "poll_update", payload = JSONObject())
    }

    fun voteInPoll(optionIndex: Int) {
        val poll = _uiState.value.activePoll ?: return
        if (poll.myVoteIndex != null) return
        val nextVotes = poll.votes.toMutableMap()
        nextVotes[optionIndex] = (nextVotes[optionIndex] ?: 0) + 1
        _uiState.update { it.copy(activePoll = poll.copy(votes = nextVotes, myVoteIndex = optionIndex)) }
        realtimeSession?.sendBroadcast(
            event = "poll_vote",
            payload = JSONObject().put("optionIndex", optionIndex)
        )
    }

    fun submitQuestion(rawQuestion: String) {
        val qText = rawQuestion.trim()
        if (qText.isEmpty()) return
        val st = _uiState.value
        val name = if (st.role == LiveRole.HOST) st.hostDisplayName
        else SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
        val q = LiveQuestion(id = UUID.randomUUID().toString(), userId = st.myUserId, displayName = name, question = qText)
        _uiState.update { it.copy(questions = (listOf(q) + it.questions).take(30)) }
        realtimeSession?.sendBroadcast(
            event = "qa_question",
            payload = JSONObject().apply {
                put("id", q.id)
                put("user_id", q.userId)
                put("display_name", q.displayName)
                put("question", q.question)
            }
        )
    }

    fun saveTitleAndWelcome(newTitle: String, newWelcome: String) {
        val streamId = _uiState.value.activeStream?.id
        _uiState.update {
            it.copy(
                title = newTitle.trim().take(75),
                welcomeMessage = newWelcome.trim().take(160),
                toastMessage = "Stream details updated"
            )
        }
        if (!streamId.isNullOrBlank()) {
            viewModelScope.launch {
                supabase.updateStreamMetadata(streamId, newTitle, newWelcome)
            }
        }
    }

    fun setViewerHalfMode(enabled: Boolean) {
        val st = _uiState.value
        if (st.role != LiveRole.VIEWER) return
        val safeEnabled = if (st.mode == LiveMode.TOGETHER) false else enabled
        if (st.viewerHalfMode == safeEnabled) return
        _uiState.update {
            it.copy(
                viewerHalfMode = safeEnabled,
                viewerHalfCommentsOpen = if (!safeEnabled) false else it.viewerHalfCommentsOpen
            )
        }
        val curId = _uiState.value.activeStream?.id.orEmpty()
        if (safeEnabled) loadRecommendedStreams(curId)
    }

    fun toggleViewerHalfMode() {
        val st = _uiState.value
        if (st.role != LiveRole.VIEWER || st.mode == LiveMode.TOGETHER) return
        setViewerHalfMode(!st.viewerHalfMode)
    }

    fun toggleViewerHalfComments() {
        _uiState.update { it.copy(viewerHalfCommentsOpen = !it.viewerHalfCommentsOpen) }
    }

    fun setViewerHalfCommentsOpen(open: Boolean) {
        _uiState.update { it.copy(viewerHalfCommentsOpen = open) }
    }

    fun retryCameraAndConnection() {
        val st = _uiState.value
        if (!st.isLiveActive) return
        val sessionEpoch = sessionGuard.current()
        if (st.role == LiveRole.HOST) {
            val connectionAttempt = primaryConnectionSeq.incrementAndGet()
            agoraController.startLocalPreview(agoraState.value.isFrontCamera)
            val stream = st.activeStream ?: return
            viewModelScope.launch {
                val ch = AgoraChannelMath.streamIdToChannel(stream.id)
                val uid = AgoraChannelMath.userIdToAgoraUid(st.myUserId)
                val tk = supabase.fetchAgoraToken(ch, "publisher", uid)
                if (!sessionGuard.isCurrent(sessionEpoch) ||
                    primaryConnectionSeq.get() != connectionAttempt ||
                    _uiState.value.activeStream?.id != stream.id
                ) return@launch
                if (tk.ok) {
                    agoraController.joinPrimaryChannel(tk.appId, tk.token, ch, uid, true, forceRejoin = true)
                    _uiState.update { it.copy(statusBanner = null) }
                } else {
                    _uiState.update { it.copy(statusBanner = tk.error) }
                }
            }
        } else {
            val stream = st.activeStream ?: return
            val myName = SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Viewer"
            val myHandle = SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "viewer"
            connectViewerToStream(stream, st.myUserId, myName, myHandle, sessionEpoch)
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun endBroadcast(showSummary: Boolean = true) {
        if (!sessionGuard.end()) return
        val st = _uiState.value
        roomsConnectionSeq.incrementAndGet()
        timerJob?.cancel()
        roomsPollJob?.cancel()
        globalHeartbeatJob?.cancel()
        viewerWatchdogJob?.cancel()
        likeComboHideJob?.cancel()
        val streamId = st.activeStream?.id
        val session = realtimeSession
        if (st.role == LiveRole.VIEWER && !st.myUserId.isBlank()) {
            if (st.viewerJoinedSeat) {
                session?.sendBroadcast(
                    event = "together_guest_left",
                    payload = JSONObject().put("user_id", st.myUserId)
                )
            } else if (st.pendingTogetherSeatInvite || st.joiningTogetherSeat) {
                session?.sendBroadcast(
                    event = "together_invite_declined",
                    payload = JSONObject().put("user_id", st.myUserId)
                )
            }
        }
        if (st.role == LiveRole.HOST && !streamId.isNullOrBlank()) {
            session?.sendBroadcast(
                event = "stream_ended",
                payload = JSONObject().put("streamId", streamId)
            )
            session?.sendBroadcast(
                topic = session.globalTopic,
                event = "stream_ended",
                payload = JSONObject().put("streamId", streamId)
            )
            // Process-scoped non-cancellable DB cleanup so finishing/closing the Activity ALWAYS removes the stream!
            supabase.endLiveStreamFireAndForget(streamId, st.myUserId)
        }
        if (!streamId.isNullOrBlank() && hasUnflushedLikes) {
            hasUnflushedLikes = false
            supabase.persistLikesCountFireAndForget(streamId, st.likesCount)
        }
        session?.close()
        realtimeSession = null
        agoraController.release()
        _uiState.update {
            it.copy(
                isStarting = false,
                isLiveActive = false,
                pendingTogetherSeatInvite = false,
                joiningTogetherSeat = false,
                togetherInvitedUserIds = emptySet(),
                streamEndedSummary = showSummary && st.role == LiveRole.HOST
            )
        }
    }

    private fun appendChat(msg: LiveChatMessage) {
        _uiState.update { cur ->
            if (cur.chatMessages.any { it.id == msg.id }) cur
            else cur.copy(chatMessages = (cur.chatMessages + msg).takeLast(80))
        }
    }

    private fun mergeComments(incoming: List<LiveChatMessage>) {
        _uiState.update { cur ->
            val byId = LinkedHashMap<String, LiveChatMessage>()
            for (m in cur.chatMessages) byId[m.id] = m
            for (m in incoming) byId[m.id] = m
            cur.copy(chatMessages = byId.values.sortedBy { it.timestampMs }.takeLast(80))
        }
    }

    private fun parseCommentTimestamp(raw: String?): Long {
        if (raw.isNullOrBlank() || raw == "null") return 0L
        val formats = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        for (pattern in formats) {
            try {
                val sdf = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
                sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
                val d = sdf.parse(raw.trim())
                if (d != null) return d.time
            } catch (_: Exception) {}
        }
        return 0L
    }

    private fun spawnFloatingHeartBurst(count: Int) {
        val burst = count.coerceIn(1, 5)
        for (i in 0 until burst) {
            if (i == 0) {
                spawnFloatingHeart()
            } else {
                viewModelScope.launch {
                    delay(i * 95L)
                    spawnFloatingHeart()
                }
            }
        }
    }

    private fun spawnFloatingHeart() {
        val colors = LiveLikeMath.heartColorsArgb
        val id = heartSeq.getAndIncrement()
        val heart = FloatingHeart(
            id = id,
            xFraction = 0.62f + ((id % 11) * 0.028f),
            colorArgb = colors[(id % colors.size).toInt()]
        )
        _uiState.update { it.copy(floatingHearts = (it.floatingHearts + heart).takeLast(24)) }
        viewModelScope.launch {
            delay(1800L)
            _uiState.update { cur -> cur.copy(floatingHearts = cur.floatingHearts.filterNot { it.id == id }) }
        }
    }

    private fun parseStreamRecord(rawJson: String): LiveStreamRecord? {
        return try {
            val o = JSONObject(rawJson)
            val id = o.optString("id").ifBlank { o.optString("stream_key") }
            if (id.isBlank()) return null
            val prof = o.optJSONObject("host_profile") ?: o.optJSONObject("profiles")
            val partnerProf = o.optJSONObject("partner_profile")
            val partnerStreamId = o.optString("partner_stream_id").takeIf { it.isNotBlank() && it != "null" }
            val partnerUserId = o.optString("partner_user_id").takeIf { it.isNotBlank() && it != "null" }
            val guestArr = o.optJSONArray("together_guests")
            val guestAvatars = mutableListOf<String>()
            var guestCount = o.optInt("guest_count", 0)
            if (guestArr != null) {
                guestCount = maxOf(guestCount, guestArr.length())
                for (gi in 0 until guestArr.length()) {
                    val gObj = guestArr.optJSONObject(gi) ?: continue
                    val gAv = gObj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                    if (gAv != null && guestAvatars.size < 4) guestAvatars.add(gAv)
                }
            }
            val rawModeWire = o.optString("room_type").ifBlank { o.optString("mode") }
            val resolvedMode = when {
                rawModeWire.equals("rooms", ignoreCase = true) || !partnerStreamId.isNullOrBlank() -> LiveMode.ROOMS
                rawModeWire.equals("together", ignoreCase = true) ||
                    rawModeWire.equals("multi_guests", ignoreCase = true) ||
                    rawModeWire.equals("multi_8", ignoreCase = true) ||
                    guestCount > 0 -> LiveMode.TOGETHER
                else -> LiveMode.SOLO
            }
            LiveStreamRecord(
                id = id,
                userId = o.optString("user_id"),
                title = o.optString("title").ifBlank { "Live Broadcast" },
                streamKey = o.optString("stream_key", id),
                roomType = resolvedMode,
                hostDisplayName = prof?.optString("display_name")?.takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) && !it.equals("live creator", ignoreCase = true) }
                    ?: prof?.optString("username")?.takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                    ?: o.optString("host_display_name").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
                    ?: o.optString("title").replace(Regex("'?s\\s+(live|room|stream)$", RegexOption.IGNORE_CASE), "").trim().takeIf { it.isNotBlank() && !it.equals("Live Broadcast", ignoreCase = true) && !it.equals("Live Stream", ignoreCase = true) }
                    ?: "Loading...",
                hostUsername = prof?.optString("username").orEmpty(),
                hostAvatarUrl = prof?.optString("avatar_url")?.takeIf { it.isNotBlank() && it != "null" },
                thumbnailUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" },
                welcomeMessage = o.optString("welcome_message").takeIf { it.isNotBlank() && it != "null" },
                viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                likesCount = o.optInt("likes_count", 0),
                togetherSlots = o.optInt("together_slots", 4).coerceIn(3, 10),
                partnerStreamId = partnerStreamId,
                partnerUserId = partnerUserId,
                partnerDisplayName = partnerProf?.optString("display_name")?.takeIf { it.isNotBlank() },
                partnerAvatarUrl = partnerProf?.optString("avatar_url")?.takeIf { it.isNotBlank() && it != "null" },
                togetherGuestCount = guestCount,
                guestAvatarUrls = guestAvatars
            )
        } catch (e: Exception) {
            Log.e(TAG, "parseStreamRecord error", e)
            null
        }
    }

    override fun onCleared() {
        val st = _uiState.value
        val activeId = st.activeStream?.id
        if (!activeId.isNullOrBlank() && hasUnflushedLikes) {
            hasUnflushedLikes = false
            supabase.persistLikesCountFireAndForget(activeId, st.likesCount)
        }
        if (st.role == LiveRole.HOST && st.isLiveActive && !activeId.isNullOrBlank()) {
            supabase.endLiveStreamFireAndForget(activeId, st.myUserId)
        }
        timerJob?.cancel()
        roomsPollJob?.cancel()
        globalHeartbeatJob?.cancel()
        viewerWatchdogJob?.cancel()
        likeComboHideJob?.cancel()
        realtimeSession?.close()
        agoraController.release()
        super.onCleared()
    }

    companion object {
        private const val TAG = "LiveStreamVM"
    }
}
