package com.banterlore.app.live

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.FontScaleHelper

/**
 * Pure Native Android Agora Livestream Activity — ZERO WebView compositing.
 *
 * Supports:
 * - Host Setup Wizard (Solo, Rooms, Together) + Optional Feed Cover Photo via Android Photo Picker
 * - Direct hardware SurfaceView (Solo & Rooms) and rounded TextureView (Together)
 * - Viewer Fullscreen & Half-Mode Recommendations + Live Chat, Likes, Gifts, Polls
 * - Material 3 native ModalBottomSheets & AlertDialogs (never blocked or overlapped)
 */
class LiveStreamActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase))
    }

    private val viewModel: LiveStreamViewModel by viewModels()

    private var pendingStartBroadcastAfterPerm = false
    private var pendingSkipGoalsAfterPerm = false

    private val cameraMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camOk = grants[Manifest.permission.CAMERA] == true || hasPermission(Manifest.permission.CAMERA)
        val micOk = grants[Manifest.permission.RECORD_AUDIO] == true || hasPermission(Manifest.permission.RECORD_AUDIO)
        val allGranted = camOk && micOk
        val pendingSeatInvite = viewModel.uiState.value.pendingTogetherSeatInvite
        viewModel.onPermissionsResult(allGranted)
        if (pendingSeatInvite) {
            viewModel.onTogetherSeatPermissionResult(allGranted)
        } else if (allGranted && pendingStartBroadcastAfterPerm) {
            val skip = pendingSkipGoalsAfterPerm
            pendingStartBroadcastAfterPerm = false
            viewModel.startBroadcast(skipGoals = skip)
        } else if (!allGranted && pendingStartBroadcastAfterPerm) {
            pendingStartBroadcastAfterPerm = false
            Toast.makeText(
                this,
                "Camera and Microphone permissions are required to go live.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val coverPhotoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.setCoverUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Sync Supabase session passed from WebView bridge if present so Host auth never misses
        SupabaseClient.init(this)
        val passedUid = intent.getStringExtra(EXTRA_USER_ID)
        val passedAccess = intent.getStringExtra(EXTRA_ACCESS_TOKEN)
        val passedRefresh = intent.getStringExtra(EXTRA_REFRESH_TOKEN)
        val passedDisplay = intent.getStringExtra(EXTRA_DISPLAY_NAME)
        val passedUsername = intent.getStringExtra(EXTRA_USERNAME)
        if (!passedUid.isNullOrBlank() || !passedAccess.isNullOrBlank()) {
            SupabaseClient.persistSession(
                context = this,
                userId = passedUid,
                accessToken = passedAccess,
                displayName = passedDisplay,
                username = passedUsername,
                refreshToken = passedRefresh
            )
        }

        val roleWire = intent.getStringExtra(EXTRA_ROLE) ?: ROLE_HOST
        val hasCamMic = hasPermission(Manifest.permission.CAMERA) && hasPermission(Manifest.permission.RECORD_AUDIO)
        viewModel.onPermissionsResult(hasCamMic)

        if (roleWire.equals(ROLE_VIEWER, ignoreCase = true)) {
            val streamJson = intent.getStringExtra(EXTRA_STREAM_JSON).orEmpty()
            if (streamJson.isBlank()) {
                finish()
                return
            }
            viewModel.initViewerMode(streamJson)
        } else {
            val initialMode = intent.getStringExtra(EXTRA_INITIAL_MODE)
            val partnerJson = intent.getStringExtra(EXTRA_PARTNER_JSON)
            viewModel.initHostMode(initialMode, partnerJson)
            if (!hasCamMic) {
                cameraMicPermissionLauncher.launch(
                    arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                )
            }
        }

        setContent {
            FontScaleHelper.LockMediumFontScale {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(0xFFE11D48),
                        secondary = Color(0xFFE5E7EB),
                        tertiary = Color(0xFF9CA3AF),
                        background = Color(0xFF0A0A0D),
                        surface = Color(0xFF141418)
                    ),
                    typography = com.banterlore.app.utils.BanterLoreTypography
                ) {
                    LiveStreamRootScreen()
                }
            }
        }
    }

    @Composable
    private fun LiveStreamRootScreen() {
        val ui by viewModel.uiState.collectAsStateWithLifecycle()
        val agora by viewModel.agoraState.collectAsStateWithLifecycle()

        var showOptionsSheet by remember { mutableStateOf(false) }
        var showEndConfirm by remember { mutableStateOf(false) }
        var showViewerLeaveConfirm by remember { mutableStateOf(false) }
        var showEditDetails by remember { mutableStateOf(false) }
        var showCreatePoll by remember { mutableStateOf(false) }
        var showQaSheet by remember { mutableStateOf(false) }
        var showGuestsSheet by remember { mutableStateOf(false) }
        var showGiftSheet by remember { mutableStateOf(false) }
        var showShareOverlay by remember { mutableStateOf(false) }

        fun handleReturnOrLeaveAction() {
            when {
                ui.role == LiveRole.VIEWER && ui.streamEndedByHostNotice -> {
                    finishWithStreamResult(ui.activeStream?.id)
                }
                ui.role == LiveRole.HOST && ui.isLiveActive -> showEndConfirm = true
                ui.role == LiveRole.HOST && !ui.isLiveActive && ui.setupStep > 1 -> viewModel.setSetupStep(ui.setupStep - 1)
                ui.role == LiveRole.HOST -> {
                    viewModel.endBroadcast(showSummary = false)
                    finishWithStreamResult(null)
                }
                ui.role == LiveRole.VIEWER && ui.mode == LiveMode.TOGETHER -> {
                    showViewerLeaveConfirm = true
                }
                ui.role == LiveRole.VIEWER && !ui.viewerHalfMode -> {
                    viewModel.setViewerHalfMode(true)
                }
                ui.role == LiveRole.VIEWER -> {
                    showViewerLeaveConfirm = true
                }
                else -> {
                    viewModel.endBroadcast(showSummary = false)
                    finishWithStreamResult(null)
                }
            }
        }

        // Surface short toast notifications cleanly
        LaunchedEffect(ui.toastMessage) {
            val msg = ui.toastMessage
            if (!msg.isNullOrBlank()) {
                Toast.makeText(this@LiveStreamActivity, msg, Toast.LENGTH_SHORT).show()
                viewModel.clearToast()
            }
        }

        // Request Camera/Mic before promoting a viewer whose Together invitation was accepted.
        LaunchedEffect(ui.pendingTogetherSeatInvite) {
            if (ui.pendingTogetherSeatInvite) {
                if (hasPermission(Manifest.permission.CAMERA) && hasPermission(Manifest.permission.RECORD_AUDIO)) {
                    viewModel.onTogetherSeatPermissionResult(true)
                } else {
                    cameraMicPermissionLauncher.launch(
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                    )
                }
            }
        }

        // Handle Android hardware Back button safely
        BackHandler {
            when {
                ui.role == LiveRole.VIEWER && ui.streamEndedByHostNotice -> finishWithStreamResult(ui.activeStream?.id)
                showShareOverlay -> showShareOverlay = false
                showOptionsSheet -> showOptionsSheet = false
                showEditDetails -> showEditDetails = false
                showCreatePoll -> showCreatePoll = false
                showQaSheet -> showQaSheet = false
                showGuestsSheet -> showGuestsSheet = false
                showGiftSheet -> showGiftSheet = false
                ui.insufficientCoinsRequired != null -> viewModel.dismissInsufficientCoins()
                showEndConfirm -> showEndConfirm = false
                showViewerLeaveConfirm -> showViewerLeaveConfirm = false
                ui.viewerHalfMode && ui.viewerHalfCommentsOpen -> viewModel.setViewerHalfCommentsOpen(false)
                ui.streamEndedSummary -> finishWithStreamResult(ui.activeStream?.id)
                else -> handleReturnOrLeaveAction()
            }
        }

        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            when {
                ui.streamEndedSummary -> {
                    StreamEndedSummaryScreen(
                        ui = ui,
                        onDone = { finishWithStreamResult(ui.activeStream?.id) }
                    )
                }
                ui.role == LiveRole.HOST && !ui.isLiveActive -> {
                    HostSetupWizard(
                        ui = ui,
                        agora = agora,
                        onClose = { finishWithStreamResult(null) },
                        onSelectMode = viewModel::selectMode,
                        onSetStep = viewModel::setSetupStep,
                        onTitleChange = viewModel::updateTitle,
                        onWelcomeChange = viewModel::updateWelcomeMessage,
                        onPickCoverPhoto = {
                            coverPhotoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onClearCoverPhoto = { viewModel.setCoverUri(null) },
                        onToggleCameraFacing = {
                            viewModel.agoraController.startLocalPreview(!agora.isFrontCamera)
                        },
                        onSetTogetherSlots = viewModel::setTogetherSlots,
                        onToggleGiftGoal = viewModel::toggleGiftGoal,
                        onRemoveGiftGoal = viewModel::removeGiftGoal,
                        onSetGiftCategory = viewModel::setGiftCategory,
                        onGoLive = { skipGoals ->
                            if (hasPermission(Manifest.permission.CAMERA) && hasPermission(Manifest.permission.RECORD_AUDIO)) {
                                viewModel.startBroadcast(skipGoals = skipGoals)
                            } else {
                                pendingStartBroadcastAfterPerm = true
                                pendingSkipGoalsAfterPerm = skipGoals
                                cameraMicPermissionLauncher.launch(
                                    arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                                )
                            }
                        }
                    )
                }
                ui.role == LiveRole.HOST && ui.isLiveActive && !ui.permissionsGranted -> {
                    PermissionRequiredOverlay(
                        onGrantClick = {
                            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                                cameraMicPermissionLauncher.launch(
                                    arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                                )
                            } else {
                                openAppPermissionSettings()
                            }
                        },
                        onClose = {
                            viewModel.endBroadcast(showSummary = false)
                            finishWithStreamResult(ui.activeStream?.id)
                        }
                    )
                }
                else -> {
                    // ACTIVE LIVESTREAM SCREEN (Host or Viewer)
                    if (ui.role == LiveRole.VIEWER && ui.streamEndedByHostNotice) {
                        // Livestream ended by host: automatically enter Half-Screen, hide all live buttons,
                        // display clean ended notice above and suggested live cubes below. Back exits immediately.
                        Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                            ViewerStreamEndedStage(
                                ui = ui,
                                modifier = Modifier.weight(0.36f)
                            )
                            ViewerHalfModeRecommendations(
                                recommended = ui.recommendedStreams,
                                onSelectStream = viewModel::switchViewerStream,
                                isStreamEnded = true,
                                onBackToFeeds = { finishWithStreamResult(ui.activeStream?.id) },
                                modifier = Modifier.weight(0.64f)
                            )
                        }
                    } else if (ui.role == LiveRole.VIEWER && ui.mode != LiveMode.TOGETHER && ui.viewerHalfMode) {
                        val density = LocalDensity.current
                        var dragDeltaPx by remember(ui.activeStream?.id, ui.viewerHalfMode) { mutableFloatStateOf(0f) }
                        val expandThresholdPx = remember(density) { with(density) { 68.dp.toPx() } }

                        BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color(0xFF0A0B0F))) {
                            val totalHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                            val baseStageFraction = if (ui.mode == LiveMode.ROOMS) 0.42f else 0.40f
                            val extraFraction = (dragDeltaPx / totalHeightPx).coerceIn(0f, 1f - baseStageFraction)
                            val stageHeightDp = with(density) {
                                (totalHeightPx * (baseStageFraction + extraFraction)).toDp()
                            }

                            Column(modifier = Modifier.fillMaxSize()) {
                                // Top Half: Entire stream pushed cleanly upward (Left/Right side-by-side for Rooms!)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(stageHeightDp)
                                        .background(Color.Black)
                                ) {
                                    ActiveLiveStage(
                                        ui = ui,
                                        agora = agora,
                                        agoraController = viewModel.agoraController,
                                        onRequestSeat = viewModel::requestTogetherSeat,
                                        onDoubleTapLike = viewModel::sendLike,
                                        onSingleTapStage = { viewModel.setViewerHalfMode(false) },
                                        isHalfMode = true,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    FloatingHeartsLayer(
                                        hearts = ui.floatingHearts,
                                        likeComboCount = ui.likeComboCount,
                                        likeComboVisible = ui.likeComboVisible
                                    )
                                    LiveTopHud(
                                        ui = ui,
                                        agora = agora,
                                        onNextPartner = viewModel::nextRoomsPartner,
                                        onEndOrLeave = { handleReturnOrLeaveAction() },
                                        onOpenMenu = { showOptionsSheet = true },
                                        onOpenShare = { showShareOverlay = true },
                                        onToggleHalfMode = viewModel::toggleViewerHalfMode,
                                        onRetry = viewModel::retryCameraAndConnection
                                    )
                                }

                                // Distinct separator/info bar with drag-down handle to restore fullscreen
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerInput(expandThresholdPx) {
                                            detectVerticalDragGestures(
                                                onDragStart = { dragDeltaPx = 0f },
                                                onVerticalDrag = { _, dragAmount ->
                                                    dragDeltaPx = (dragDeltaPx + dragAmount).coerceAtLeast(0f)
                                                },
                                                onDragEnd = {
                                                    if (dragDeltaPx >= expandThresholdPx) {
                                                        dragDeltaPx = 0f
                                                        viewModel.setViewerHalfMode(false)
                                                    } else {
                                                        dragDeltaPx = 0f
                                                    }
                                                },
                                                onDragCancel = { dragDeltaPx = 0f }
                                            )
                                        }
                                ) {
                                    ViewerHalfModeStreamDetailsBar(
                                        ui = ui,
                                        onToggleFollow = viewModel::toggleFollowHost,
                                        onToggleComments = viewModel::toggleViewerHalfComments,
                                        onOpenGifts = {
                                            viewModel.refreshWalletBalance()
                                            showGiftSheet = true
                                        },
                                        onSendLike = viewModel::sendLike,
                                        onOpenOptions = { showOptionsSheet = true },
                                        onExpandFullscreen = { viewModel.setViewerHalfMode(false) },
                                        dragProgress = (dragDeltaPx / expandThresholdPx).coerceIn(0f, 1f)
                                    )
                                }

                                if (ui.viewerHalfCommentsOpen) {
                                    ViewerHalfModeCommentsPanel(
                                        ui = ui,
                                        onSendChat = viewModel::sendChatMessage,
                                        onSendLike = viewModel::sendLike,
                                        onOpenGifts = {
                                            viewModel.refreshWalletBalance()
                                            showGiftSheet = true
                                        },
                                        onOpenShare = { showShareOverlay = true },
                                        onCloseComments = { viewModel.setViewerHalfCommentsOpen(false) },
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    ViewerHalfModeRecommendations(
                                        recommended = ui.recommendedStreams,
                                        onSelectStream = viewModel::switchViewerStream,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    } else if (ui.mode == LiveMode.TOGETHER) {
                        Column(modifier = Modifier.fillMaxSize().background(Color(0xFF09090D))) {
                            LiveTopHud(
                                ui = ui,
                                agora = agora,
                                onNextPartner = viewModel::nextRoomsPartner,
                                onEndOrLeave = { handleReturnOrLeaveAction() },
                                onOpenMenu = { showOptionsSheet = true },
                                onOpenShare = { showShareOverlay = true },
                                onToggleHalfMode = viewModel::toggleViewerHalfMode,
                                onRetry = viewModel::retryCameraAndConnection
                            )

                            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                                ActiveLiveStage(
                                    ui = ui,
                                    agora = agora,
                                    agoraController = viewModel.agoraController,
                                    onRequestSeat = viewModel::requestTogetherSeat,
                                    onDoubleTapLike = viewModel::sendLike,
                                    modifier = Modifier.fillMaxSize()
                                )
                                FloatingHeartsLayer(
                                    hearts = ui.floatingHearts,
                                    likeComboCount = ui.likeComboCount,
                                    likeComboVisible = ui.likeComboVisible
                                )
                            }

                            LiveBottomChatAndControls(
                                ui = ui,
                                agora = agora,
                                onSendChat = viewModel::sendChatMessage,
                                onSendLike = viewModel::sendLike,
                                onFlipCamera = { viewModel.agoraController.flipCamera() },
                                onToggleMic = { viewModel.agoraController.setMicMuted(!agora.isMicMuted) },
                                onToggleCamera = { viewModel.agoraController.setCameraMuted(!agora.isCameraMuted) },
                                onToggleRemoteAudio = { viewModel.agoraController.setRemoteAudioMuted(!agora.isRemoteAudioMuted) },
                                onOpenGifts = {
                                    viewModel.refreshWalletBalance()
                                    showGiftSheet = true
                                },
                                onOpenShare = { showShareOverlay = true },
                                onRequestSeat = viewModel::requestTogetherSeat,
                                onVotePoll = viewModel::voteInPoll,
                                onClosePoll = viewModel::closeLivePoll
                            )
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            ActiveLiveStage(
                                ui = ui,
                                agora = agora,
                                agoraController = viewModel.agoraController,
                                onRequestSeat = viewModel::requestTogetherSeat,
                                onDoubleTapLike = viewModel::sendLike,
                                modifier = Modifier.fillMaxSize()
                            )

                            FloatingHeartsLayer(
                                hearts = ui.floatingHearts,
                                likeComboCount = ui.likeComboCount,
                                likeComboVisible = ui.likeComboVisible
                            )

                            Box(modifier = Modifier.align(Alignment.TopCenter)) {
                                LiveTopHud(
                                    ui = ui,
                                    agora = agora,
                                    onNextPartner = viewModel::nextRoomsPartner,
                                    onEndOrLeave = { handleReturnOrLeaveAction() },
                                    onOpenMenu = { showOptionsSheet = true },
                                    onOpenShare = { showShareOverlay = true },
                                    onToggleHalfMode = viewModel::toggleViewerHalfMode,
                                    onRetry = viewModel::retryCameraAndConnection
                                )
                            }

                            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                                LiveBottomChatAndControls(
                                    ui = ui,
                                    agora = agora,
                                    onSendChat = viewModel::sendChatMessage,
                                    onSendLike = viewModel::sendLike,
                                    onFlipCamera = { viewModel.agoraController.flipCamera() },
                                    onToggleMic = { viewModel.agoraController.setMicMuted(!agora.isMicMuted) },
                                    onToggleCamera = { viewModel.agoraController.setCameraMuted(!agora.isCameraMuted) },
                                    onToggleRemoteAudio = { viewModel.agoraController.setRemoteAudioMuted(!agora.isRemoteAudioMuted) },
                                    onOpenGifts = {
                                        viewModel.refreshWalletBalance()
                                        showGiftSheet = true
                                    },
                                    onOpenShare = { showShareOverlay = true },
                                    onRequestSeat = viewModel::requestTogetherSeat,
                                    onVotePoll = viewModel::voteInPoll,
                                    onClosePoll = viewModel::closeLivePoll
                                )
                            }
                        }
                    }
                }
            }

            // Native Material 3 Modals & BottomSheets (rendered in their own Window above SurfaceView!)
            if (showOptionsSheet && !ui.streamEndedByHostNotice) {
                LiveOptionsSheet(
                    ui = ui,
                    agora = agora,
                    onDismiss = { showOptionsSheet = false },
                    onFlipCamera = { viewModel.agoraController.flipCamera() },
                    onToggleMic = { viewModel.agoraController.setMicMuted(!agora.isMicMuted) },
                    onToggleCamera = { viewModel.agoraController.setCameraMuted(!agora.isCameraMuted) },
                    onToggleTorch = { viewModel.agoraController.setTorchEnabled(!agora.isTorchOn) },
                    onToggleHalfMode = viewModel::toggleViewerHalfMode,
                    onToggleRemoteAudio = { viewModel.agoraController.setRemoteAudioMuted(!agora.isRemoteAudioMuted) },
                    onOpenEditDetails = { showEditDetails = true },
                    onOpenCreatePoll = { showCreatePoll = true },
                    onOpenQa = { showQaSheet = true },
                    onOpenGuests = { showGuestsSheet = true },
                    onOpenShare = { showShareOverlay = true },
                    onRefreshStream = viewModel::retryCameraAndConnection
                )
            }

            if (showEndConfirm) {
                EndStreamConfirmDialog(
                    onDismiss = { showEndConfirm = false },
                    onConfirmEnd = {
                        showEndConfirm = false
                        viewModel.endBroadcast(showSummary = true)
                    }
                )
            }

            if (showViewerLeaveConfirm) {
                LeaveStreamConfirmDialog(
                    onDismiss = { showViewerLeaveConfirm = false },
                    onConfirmLeave = {
                        showViewerLeaveConfirm = false
                        viewModel.endBroadcast(showSummary = false)
                        finishWithStreamResult(null)
                    }
                )
            }

            if (showEditDetails) {
                EditDetailsDialog(
                    initialTitle = ui.title,
                    initialWelcome = ui.welcomeMessage,
                    onDismiss = { showEditDetails = false },
                    onSave = viewModel::saveTitleAndWelcome
                )
            }

            if (showCreatePoll) {
                CreatePollDialog(
                    onDismiss = { showCreatePoll = false },
                    onCreate = viewModel::createLivePoll
                )
            }

            if (showQaSheet) {
                QaBottomSheet(
                    ui = ui,
                    onDismiss = { showQaSheet = false },
                    onSubmitQuestion = viewModel::submitQuestion
                )
            }

            if (showGuestsSheet) {
                TogetherGuestsSheet(
                    ui = ui,
                    onDismiss = { showGuestsSheet = false },
                    onAccept = viewModel::acceptTogetherRequest,
                    onDecline = viewModel::declineTogetherRequest
                )
            }

            if (showGiftSheet) {
                GiftPickerSheet(
                    walletBalance = ui.walletBalance,
                    walletLoaded = ui.walletLoaded,
                    sendingGift = ui.sendingGift,
                    onDismiss = { showGiftSheet = false },
                    onSendGift = viewModel::sendGift,
                    onTopUpCoins = {
                        viewModel.endBroadcast(showSummary = false)
                        finishWithStreamResult(null, openTopUp = true)
                    }
                )
            }

            ui.insufficientCoinsRequired?.let { needed ->
                InsufficientCoinsDialog(
                    currentBalance = ui.walletBalance,
                    requiredCoins = needed,
                    onDismiss = viewModel::dismissInsufficientCoins,
                    onTopUp = {
                        viewModel.endBroadcast(showSummary = false)
                        finishWithStreamResult(null, openTopUp = true)
                    }
                )
            }

            if (showShareOverlay) {
                LiveShareOverlay(
                    ui = ui,
                    onDismiss = { showShareOverlay = false }
                )
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openAppPermissionSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun finishWithStreamResult(endedStreamId: String?, openTopUp: Boolean = false) {
        val result = Intent().apply {
            if (!endedStreamId.isNullOrBlank()) {
                putExtra(RESULT_ENDED_STREAM_ID, endedStreamId)
            }
            if (openTopUp) {
                putExtra(RESULT_OPEN_TOPUP, true)
            }
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    override fun onDestroy() {
        if (isFinishing) {
            viewModel.endBroadcast(showSummary = false)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROLE = "extra_role"
        const val EXTRA_INITIAL_MODE = "extra_initial_mode"
        const val EXTRA_PARTNER_JSON = "extra_partner_json"
        const val EXTRA_STREAM_JSON = "extra_stream_json"
        const val EXTRA_USER_ID = "extra_user_id"
        const val EXTRA_ACCESS_TOKEN = "extra_access_token"
        const val EXTRA_REFRESH_TOKEN = "extra_refresh_token"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
        const val EXTRA_USERNAME = "extra_username"
        const val ROLE_HOST = "host"
        const val ROLE_VIEWER = "viewer"
        const val RESULT_ENDED_STREAM_ID = "ended_stream_id"
        const val RESULT_OPEN_TOPUP = "open_coin_topup"
    }
}
