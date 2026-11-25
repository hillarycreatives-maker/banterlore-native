package com.banterlore.app.camera

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.banterlore.app.utils.HapticsHelper
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val MAX_VIDEO_DURATION_SECONDS = 180L // 3 minutes max

private val StudioWhite = Color(0xFFFFFFFF)
private val StudioSurfaceAlt = Color(0xFFF5F6F8)
private val StudioChipBg = Color(0xFFF0F2F5)
private val StudioHairline = Color(0xFFE4E6EB)
private val StudioInk = Color(0xFF050505)
private val StudioInkMuted = Color(0xFF65676B)
private val StudioRed = Color(0xFFE11D48)

data class WordsBgPreset(
    val key: String,
    val label: String,
    val colors: List<Color>
)

private val WORDS_BG_PRESETS = listOf(
    WordsBgPreset(
        key = "ember",
        label = "Ember",
        colors = listOf(Color(0xFFFB7185), Color(0xFFEC4899), Color(0xFFEF4444))
    ),
    WordsBgPreset(
        key = "ocean",
        label = "Ocean",
        colors = listOf(Color(0xFF0891B2), Color(0xFF1D4ED8), Color(0xFF3730A3))
    ),
    WordsBgPreset(
        key = "purple",
        label = "Royal",
        colors = listOf(Color(0xFF7B1FA2), Color(0xFF4A148C))
    ),
    WordsBgPreset(
        key = "forest",
        label = "Forest",
        colors = listOf(Color(0xFF047857), Color(0xFF16A34A), Color(0xFF84CC16))
    ),
    WordsBgPreset(
        key = "sunset",
        label = "Sunset",
        colors = listOf(Color(0xFFFF6F00), Color(0xFFE91E63))
    ),
    WordsBgPreset(
        key = "galaxy",
        label = "Galaxy",
        colors = listOf(Color(0xFF4A148C), Color(0xFF1A237E), Color(0xFF006064))
    ),
    WordsBgPreset(
        key = "fire",
        label = "Flame",
        colors = listOf(Color(0xFFB71C1C), Color(0xFFFF6F00), Color(0xFFFDD835))
    ),
    WordsBgPreset(
        key = "blue",
        label = "Cobalt",
        colors = listOf(Color(0xFF1565C0), Color(0xFF0D47A1))
    ),
    WordsBgPreset(
        key = "pink",
        label = "Rose",
        colors = listOf(Color(0xFFE91E63), Color(0xFFAD1457))
    ),
    WordsBgPreset(
        key = "black",
        label = "Onyx",
        colors = listOf(Color(0xFF212121), Color(0xFF000000))
    )
)

class CameraActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context?) {
        super.attachBaseContext(com.banterlore.app.utils.FontScaleHelper.lockMediumFontScale(newBase))
    }

    private var cameraEngine: CameraEngine? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        cameraEngine?.ensureCameraBound()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val videosOnly = intent.getBooleanExtra("videos_only", false)
        val launchModeRaw = if (videosOnly) "video" else (intent.getStringExtra("launch_mode")?.lowercase(Locale.US) ?: "video")
        val initialUploadTabRaw = intent.getStringExtra("initial_upload_tab")?.lowercase(Locale.US)
            ?.let { if (videosOnly && it == "words") "camera" else it }
            ?: when (launchModeRaw) {
                "media", "picker" -> "media"
                "words", "text" -> "words"
                else -> "camera"
            }
        val initialPickerTabRaw = if (videosOnly) {
            "video"
        } else {
            intent.getStringExtra("initial_picker_tab")?.lowercase(Locale.US)
                ?: if (launchModeRaw == "photo" || launchModeRaw == "photos") "photo" else "video"
        }

        enableEdgeToEdge(
            statusBarStyle = if (initialUploadTabRaw == "camera") {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE)
            },
            navigationBarStyle = SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE)
        )
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            com.banterlore.app.utils.FontScaleHelper.LockMediumFontScale {
                val hostView = LocalView.current
                MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = StudioRed,
                    onPrimary = Color.White,
                    background = StudioWhite,
                    onBackground = StudioInk,
                    surface = StudioWhite,
                    onSurface = StudioInk,
                    surfaceVariant = StudioChipBg,
                    onSurfaceVariant = StudioInkMuted,
                    outline = StudioHairline
                )
            ) {
                CameraStudioScreen(
                    initialUploadTab = initialUploadTabRaw,
                    initialMode = if (!videosOnly && (launchModeRaw == "photo" || launchModeRaw == "photos")) "photo" else "video",
                    initialPickerTabIndex = if (!videosOnly && (initialPickerTabRaw == "photo" || initialPickerTabRaw == "photos")) 1 else 0,
                    videosOnly = videosOnly,
                    onRequestCameraPermissions = { ensureCameraAudioPermissions() },
                    onUpdateStatusBarLightIcons = { useLightIcons ->
                        try {
                            WindowCompat.getInsetsController(window, hostView).isAppearanceLightStatusBars = !useLightIcons
                        } catch (_: Exception) {}
                    },
                    onCancel = {
                        cameraEngine?.turnOffTorch(clearUserPreference = true)
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    },
                    onComplete = { mediaType, files, source ->
                        cameraEngine?.turnOffTorch(clearUserPreference = true)
                        val resultIntent = Intent().apply {
                            putExtra("media_type", mediaType)
                            putExtra("source", source)
                            putStringArrayListExtra("file_paths", ArrayList(files.map { it.absolutePath }))
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    },
                    onPublishWords = { text, bgKey ->
                        cameraEngine?.turnOffTorch(clearUserPreference = true)
                        val resultIntent = Intent().apply {
                            putExtra("publish_words_text", text)
                            putExtra("publish_words_bg", bgKey)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    },
                    onOpenQaComposer = { bgKey ->
                        cameraEngine?.turnOffTorch(clearUserPreference = true)
                        val resultIntent = Intent().apply {
                            putExtra("open_qa_composer", true)
                            putExtra("qa_bg_key", bgKey)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    },
                    onOpenOemCamera = { mode ->
                        cameraEngine?.turnOffTorch(clearUserPreference = true)
                        val resultIntent = Intent().apply {
                            putExtra("open_oem_camera", mode)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    },
                    onUpdateScreenBrightness = { boost ->
                        try {
                            val lp = window.attributes
                            lp.screenBrightness = if (boost) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                            window.attributes = lp
                        } catch (_: Exception) {}
                    },
                    onEngineReady = { engine -> cameraEngine = engine }
                )
            }
            }
        }
    }

    private fun ensureCameraAudioPermissions() {
        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasCamera) {
            cameraEngine?.ensureCameraBound()
        }
        if (!hasCamera || !hasAudio) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    override fun onResume() {
        super.onResume()
        cameraEngine?.reassertTorchIfNeeded()
    }

    override fun onStop() {
        if (isFinishing) {
            cameraEngine?.turnOffTorch(clearUserPreference = true)
        }
        super.onStop()
    }

    override fun onDestroy() {
        cameraEngine?.turnOffTorch(clearUserPreference = true)
        cameraEngine?.release()
        super.onDestroy()
    }
}

@Composable
fun CameraStudioScreen(
    initialUploadTab: String,
    initialMode: String,
    initialPickerTabIndex: Int,
    videosOnly: Boolean = false,
    onRequestCameraPermissions: () -> Unit,
    onUpdateStatusBarLightIcons: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onComplete: (mediaType: String, files: List<File>, source: String) -> Unit,
    onPublishWords: (text: String, bgKey: String) -> Unit,
    onOpenQaComposer: (bgKey: String) -> Unit,
    onOpenOemCamera: (mode: String) -> Unit,
    onUpdateScreenBrightness: (boost: Boolean) -> Unit,
    onEngineReady: (CameraEngine) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val density = LocalDensity.current

    val capturesDir = remember {
        File(context.cacheDir, "native_captures").apply { mkdirs() }
    }

    var activeUploadTab by remember {
        mutableStateOf(
            when (initialUploadTab) {
                "media", "words", "camera" -> initialUploadTab
                else -> "camera"
            }
        )
    }
    var currentMode by remember { mutableStateOf(initialMode) } // "video" | "photo"
    var isRecording by remember { mutableStateOf(false) }
    var isPaused by remember { mutableStateOf(false) }
    // Keep elapsedSec in a State object read ONLY inside small child composables so ticking
    // every second never triggers a full-screen recomposition of the camera preview!
    val elapsedSecState = remember { mutableLongStateOf(0L) }
    var isFrontCamera by remember { mutableStateOf(true) }
    var isTorchOn by remember { mutableStateOf(false) }
    var engineRef by remember { mutableStateOf<CameraEngine?>(null) }

    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(4f) }
    var selectedZoomPreset by remember { mutableIntStateOf(0) } // Default 0x wide unzoomed

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var shutterFlash by remember { mutableStateOf(false) }
    var isCapturingPhoto by remember { mutableStateOf(false) }
    var isFinalizingVideo by remember { mutableStateOf(false) }
    var discardNextFinalizedVideo by remember { mutableStateOf(false) }
    var hasPromptedCameraPerms by remember { mutableStateOf(false) }

    // Multi-photo capture list so user can take as many photos as they want before continuing
    val capturedPhotos = remember { mutableStateListOf<File>() }

    // Words composer state preserved seamlessly across tab switches
    var wordsText by remember { mutableStateOf("") }
    var selectedWordsBgKey by remember { mutableStateOf(WORDS_BG_PRESETS.first().key) }

    // Keep status bar icons crisp against the live full-bleed camera vs white Media/Words screens
    LaunchedEffect(activeUploadTab) {
        onUpdateStatusBarLightIcons(activeUploadTab == "camera")
        if (activeUploadTab == "camera") {
            engineRef?.ensureCameraBound()
            engineRef?.reassertTorchIfNeeded()
            if (!hasPromptedCameraPerms) {
                hasPromptedCameraPerms = true
                onRequestCameraPermissions()
            }
        } else {
            // Only relax screen brightness while reading Media/Words; keep user's flashlight preference active
            onUpdateScreenBrightness(false)
        }
    }

    // Boost front screen fill-light brightness when flashlight is ON and front camera is active on Camera tab
    LaunchedEffect(activeUploadTab, isTorchOn, isFrontCamera) {
        onUpdateScreenBrightness(activeUploadTab == "camera" && isTorchOn && isFrontCamera)
    }

    // Recording duration clock with 3-minute (180s) maximum auto-stop
    LaunchedEffect(isRecording, isPaused) {
        if (isRecording && !isPaused) {
            while (isRecording && !isPaused) {
                delay(1000L)
                val nextSec = elapsedSecState.longValue + 1L
                elapsedSecState.longValue = nextSec
                if (nextSec >= MAX_VIDEO_DURATION_SECONDS) {
                    Toast.makeText(context, "Maximum 3:00 video length reached", Toast.LENGTH_SHORT).show()
                    isFinalizingVideo = true
                    discardNextFinalizedVideo = false
                    engineRef?.stopRecording()
                    isRecording = false
                    isPaused = false
                    break
                }
            }
        }
    }

    // Auto-hide focus ring
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(900L)
            focusPoint = null
        }
    }

    // Shutter flash fade
    LaunchedEffect(shutterFlash) {
        if (shutterFlash) {
            delay(140L)
            shutterFlash = false
        }
    }

    // Never turn off flashlight on pause or transient dialogs; re-assert on resume and turn off only on close/dispose
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && activeUploadTab == "camera") {
                engineRef?.reassertTorchIfNeeded()
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                engineRef?.turnOffTorch(clearUserPreference = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            onUpdateScreenBrightness(false)
            engineRef?.turnOffTorch(clearUserPreference = true)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler {
        when {
            isFinalizingVideo -> {
                // Ignore back while finalizing the MP4 header
            }
            isRecording -> {
                discardNextFinalizedVideo = true
                engineRef?.stopRecording()
                isRecording = false
                isPaused = false
                elapsedSecState.longValue = 0L
                Toast.makeText(context, "Recording discarded", Toast.LENGTH_SHORT).show()
            }
            activeUploadTab != "camera" -> {
                // Returning back from MEDIA or WORDS always brings the user back to the CAMERA tab
                activeUploadTab = "camera"
            }
            else -> {
                onCancel()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (activeUploadTab == "camera") Color.Black else StudioWhite)
            .navigationBarsPadding()
            .testTag("upload_studio_root")
    ) {
        // Main active area (MEDIA | CAMERA | WORDS) rendered in the exact same space with zero twitch.
        // Keep Camera viewfinder persistently mounted and strictly clipped so it never covers overlay controls.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(if (activeUploadTab == "camera") Color.Black else StudioWhite)
                .clipToBounds()
        ) {
            // Full-Bleed Live Camera Capture Area (zero white blocks, zero white side borders)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clipToBounds()
                    .testTag("camera_screen")
            ) {
                // 1. Live Edge-to-Edge Camera Preview filling top-to-bottom above the MEDIA|CAMERA|WORDS bar
                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            clipChildren = true
                            clipToOutline = true
                        }
                        val engine = CameraEngine(ctx, lifecycleOwner, previewView)
                        engine.setZoomObserver { cur, min, max ->
                            zoomRatio = cur
                            minZoomRatio = min
                            maxZoomRatio = max
                        }
                        engine.startCamera(initialPhotoMode = currentMode == "photo") {
                            engineRef = engine
                            isFrontCamera = engine.isFrontCamera()
                            isTorchOn = engine.isTorchEnabled()
                            selectedZoomPreset = engine.getZoomPreset()
                            onEngineReady(engine)
                        }
                        previewView
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .onSizeChanged { viewfinderSize = it }
                        .pointerInput(engineRef) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) {
                                    engineRef?.multiplyZoom(zoom)
                                    selectedZoomPreset = engineRef?.getZoomPreset() ?: selectedZoomPreset
                                }
                            }
                        }
                        .pointerInput(engineRef, viewfinderSize) {
                            detectTapGestures { offset ->
                                focusPoint = offset
                                if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                    engineRef?.focusAt(offset.x, offset.y, viewfinderSize.width, viewfinderSize.height)
                                }
                            }
                        }
                )

                // Top subtle dark gradient scrim so status bar & floating icons remain readable on bright scenes
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(128.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.50f), Color.Transparent)
                            )
                        )
                        .zIndex(1f)
                )

                // Bottom subtle dark gradient scrim behind floating camera controls
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(230.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.56f))
                            )
                        )
                        .zIndex(1f)
                )

                // Tap-to-focus animated indicator ring
                focusPoint?.let { pt ->
                    val halfPx = with(density) { 32.dp.toPx() }
                    Box(
                        modifier = Modifier
                            .offset { IntOffset((pt.x - halfPx).roundToInt(), (pt.y - halfPx).roundToInt()) }
                            .size(64.dp)
                            .border(2.dp, StudioRed, RoundedCornerShape(14.dp))
                            .background(StudioRed.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                            .zIndex(2f)
                    )
                }

                // Brief shutter flash feedback
                val flashAlpha by animateFloatAsState(
                    if (shutterFlash) (if (isTorchOn) 0.90f else 0.60f) else 0f,
                    label = "shutterFlash"
                )
                if (flashAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = flashAlpha))
                            .zIndex(2f)
                    )
                }

                // 2. Floating Top Bar Overlay: Close (X), Status Badge, Prominent Flashlight Toggle Button
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .zIndex(4f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (isRecording) {
                        RecordingProgressBar(elapsedSecProvider = { elapsedSecState.longValue })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left: Close (X) button floating over camera
                        IconButton(
                            onClick = {
                                if (isRecording) {
                                    discardNextFinalizedVideo = true
                                    engineRef?.stopRecording()
                                }
                                onCancel()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .testTag("camera_close_button")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close Camera", tint = Color.White)
                        }

                        // Center: Recording timer / mode pill
                        Row(
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                .border(
                                    1.dp,
                                    if (isRecording) StudioRed.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.22f),
                                    CircleShape
                                )
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isRecording && isPaused -> Color(0xFFF59E0B)
                                            isRecording -> StudioRed
                                            currentMode == "video" -> StudioRed
                                            else -> Color(0xFF10B981)
                                        }
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            RecordingStatusLabel(
                                isRecording = isRecording,
                                isPaused = isPaused,
                                currentMode = currentMode,
                                capturedPhotoCount = capturedPhotos.size,
                                elapsedSecProvider = { elapsedSecState.longValue }
                            )
                        }

                        // Right: Prominent Flashlight ON/OFF Button (stays ON until turned off or camera/app closes)
                        Row(
                            modifier = Modifier
                                .height(48.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isTorchOn) Color(0xFFF59E0B) else Color.Black.copy(alpha = 0.45f)
                                )
                                .border(
                                    1.dp,
                                    if (isTorchOn) Color(0xFFFDE68A) else Color.White.copy(alpha = 0.22f),
                                    CircleShape
                                )
                                .clickable {
                                    val eng = engineRef ?: return@clickable
                                    eng.toggleTorch { newState -> isTorchOn = newState }
                                    HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                }
                                .padding(horizontal = 14.dp)
                                .testTag("camera_flash_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = if (isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                contentDescription = if (isTorchOn) "Turn Flashlight Off" else "Turn Flashlight On",
                                tint = if (isTorchOn) Color(0xFF1F1300) else Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isTorchOn) "ON" else "OFF",
                                color = if (isTorchOn) Color(0xFF1F1300) else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    // Multi-photo captured tray floating neatly below top header when user has taken photos
                    if (currentMode == "photo" && capturedPhotos.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black.copy(alpha = 0.58f))
                                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(end = 8.dp)
                            ) {
                                items(capturedPhotos, key = { it.absolutePath }) { photoFile ->
                                    val thumbBitmap = remember(photoFile.absolutePath) {
                                        try {
                                            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                                            BitmapFactory.decodeFile(photoFile.absolutePath, opts)?.asImageBitmap()
                                        } catch (_: Exception) {
                                            null
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color.Black.copy(alpha = 0.4f))
                                            .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                                    ) {
                                        if (thumbBitmap != null) {
                                            Image(
                                                bitmap = thumbBitmap,
                                                contentDescription = "Captured Photo",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp)
                                                .size(18.dp)
                                                .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                                                .clickable {
                                                    capturedPhotos.remove(photoFile)
                                                    try { photoFile.delete() } catch (_: Exception) {}
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove Photo",
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Button(
                                onClick = {
                                    val validPhotos = capturedPhotos.filter { it.exists() && it.length() > 0L }
                                    if (validPhotos.isNotEmpty()) {
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.SHUTTER)
                                        onComplete("photo", validPhotos, "camera")
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StudioRed,
                                    contentColor = Color.White
                                ),
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("camera_photos_next_button")
                            ) {
                                Text(
                                    text = "Next (${capturedPhotos.size})",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "Proceed to Photo Review",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // 3. Floating Bottom Camera Controls directly over the live camera preview (zero white block)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 14.dp)
                        .zIndex(4f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Zoom Quick Pills: 0x (default unzoomed wide) | 1x | 2x | 4x
                    val zoomPresets = remember { listOf(0, 1, 2, 4) }
                    Row(
                        modifier = Modifier
                            .padding(bottom = 10.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        zoomPresets.forEach { stop ->
                            val isSelected = selectedZoomPreset == stop
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (isSelected) StudioRed else Color.Transparent)
                                    .clickable {
                                        selectedZoomPreset = stop
                                        engineRef?.setZoomPreset(stop)
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("camera_zoom_${stop}x")
                            ) {
                                Text(
                                    text = "${stop}x",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // VIDEO | PHOTO Mode Selector floating over camera
                    if (!isRecording && !videosOnly) {
                        Row(
                            modifier = Modifier
                                .padding(bottom = 12.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                Triple("video", "VIDEO", Icons.Default.Videocam),
                                Triple("photo", "PHOTO", Icons.Default.PhotoCamera)
                            ).forEach { (modeKey, label, modeIcon) ->
                                val selected = currentMode == modeKey
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (selected) StudioRed else Color.Transparent)
                                        .clickable {
                                            if (currentMode != modeKey) {
                                                currentMode = modeKey
                                                engineRef?.setPhotoMode(modeKey == "photo")
                                                HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                                            }
                                        }
                                        .padding(horizontal = 18.dp, vertical = 7.dp)
                                        .testTag("camera_mode_$modeKey"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = modeIcon,
                                        contentDescription = label,
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = label,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    // Main Action Controls Row (Pause/Resume | Shutter | Flip Camera) floating over camera
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 28.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                            if (isRecording) {
                                IconButton(
                                    onClick = {
                                        val eng = engineRef ?: return@IconButton
                                        if (isPaused) {
                                            eng.resumeRecording()
                                            isPaused = false
                                        } else {
                                            eng.pauseRecording()
                                            isPaused = true
                                        }
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                    },
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(Color.Black.copy(alpha = 0.50f), CircleShape)
                                        .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                                        .testTag("camera_pause_resume_button")
                                ) {
                                    Icon(
                                        imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = if (isPaused) "Resume Recording" else "Pause Recording",
                                        tint = Color.White
                                    )
                                }
                            }
                        }

                        // Center Shutter / Record Button with crisp white ring directly over live preview
                        Box(
                            modifier = Modifier
                                .size(78.dp)
                                .border(4.dp, Color.White, CircleShape)
                                .padding(6.dp)
                                .clip(if (isRecording) RoundedCornerShape(16.dp) else CircleShape)
                                .background(
                                    when {
                                        currentMode == "photo" -> if (isCapturingPhoto) StudioRed.copy(alpha = 0.55f) else StudioRed
                                        isFinalizingVideo -> StudioRed.copy(alpha = 0.55f)
                                        else -> StudioRed
                                    }
                                )
                                .clickable(enabled = !isCapturingPhoto && !isFinalizingVideo) {
                                    val eng = engineRef ?: return@clickable
                                    HapticsHelper.trigger(context, HapticsHelper.HapticType.SHUTTER)
                                    if (currentMode == "photo") {
                                        isCapturingPhoto = true
                                        shutterFlash = true
                                        val outPhoto = File(capturesDir, "bl_photo_${System.currentTimeMillis()}.jpg")
                                        eng.takePhoto(
                                            outputFile = outPhoto,
                                            onSaved = { saved ->
                                                isCapturingPhoto = false
                                                capturedPhotos.add(saved)
                                            },
                                            onError = { errMsg ->
                                                isCapturingPhoto = false
                                                Toast.makeText(context, errMsg, Toast.LENGTH_SHORT).show()
                                            }
                                        )
                                    } else {
                                        if (isRecording) {
                                            isFinalizingVideo = true
                                            discardNextFinalizedVideo = false
                                            eng.stopRecording()
                                            isRecording = false
                                            isPaused = false
                                        } else {
                                            elapsedSecState.longValue = 0L
                                            discardNextFinalizedVideo = false
                                            val outVid = File(capturesDir, "bl_video_${System.currentTimeMillis()}.mp4")
                                            isRecording = true
                                            isPaused = false
                                            eng.startRecording(
                                                outputFile = outVid,
                                                onPaused = { isPaused = true },
                                                onResumed = { isPaused = false },
                                                onFinalized = { success ->
                                                    isRecording = false
                                                    isPaused = false
                                                    isFinalizingVideo = false
                                                    if (discardNextFinalizedVideo) {
                                                        discardNextFinalizedVideo = false
                                                        try { outVid.delete() } catch (_: Exception) {}
                                                        return@startRecording
                                                    }
                                                    if (success && outVid.exists() && outVid.length() > 0L) {
                                                        onComplete("video", listOf(outVid), "camera")
                                                    } else {
                                                        try { outVid.delete() } catch (_: Exception) {}
                                                        Toast.makeText(context, "Could not save recorded video", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                                .testTag("camera_shutter_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isRecording) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color.White)
                                )
                            } else if (currentMode == "photo") {
                                Icon(
                                    imageVector = Icons.Default.PhotoCamera,
                                    contentDescription = "Take Photo",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        // Right slot: Flip Camera (Front <-> Back) floating over preview
                        IconButton(
                            onClick = {
                                engineRef?.flipCamera { front ->
                                    isFrontCamera = front
                                    selectedZoomPreset = engineRef?.getZoomPreset() ?: 0
                                }
                                HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                            },
                            modifier = Modifier
                                .size(50.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .testTag("camera_flip_button")
                        ) {
                            Icon(Icons.Default.Cameraswitch, contentDescription = "Switch Camera", tint = Color.White)
                        }
                    }
                }
            }

            if (activeUploadTab == "media") {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(StudioWhite)
                        .statusBarsPadding()
                        .zIndex(5f)
                ) {
                    MediaPickerScreen(
                        initialTabIndex = initialPickerTabIndex,
                        appendPhotos = false,
                        isEmbeddedInStudio = true,
                        videosOnly = videosOnly,
                        onClose = {
                            // Returning from MEDIA always switches back to CAMERA
                            activeUploadTab = "camera"
                        },
                        onConfirmUris = { mediaType, stagedPaths ->
                            val files = stagedPaths.map { File(it) }.filter { it.exists() && it.length() > 0L }
                            if (files.isNotEmpty()) {
                                onComplete(mediaType, files, "picker")
                            }
                        }
                    )
                }
            } else if (activeUploadTab == "words") {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(StudioWhite)
                        .statusBarsPadding()
                        .zIndex(5f)
                ) {
                    FacebookWordsComposer(
                        text = wordsText,
                        onTextChange = { if (it.length <= 600) wordsText = it },
                        selectedBgKey = selectedWordsBgKey,
                        onSelectBgKey = { selectedWordsBgKey = it },
                        onClose = {
                            // Returning from TEXT always switches back to CAMERA
                            activeUploadTab = "camera"
                        },
                        onPublish = {
                            val trimmed = wordsText.trim()
                            if (trimmed.isNotEmpty()) {
                                HapticsHelper.trigger(context, HapticsHelper.HapticType.SHUTTER)
                                onPublishWords(trimmed, selectedWordsBgKey)
                            }
                        },
                        onSwitchToQa = {
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                            onOpenQaComposer(selectedWordsBgKey)
                        }
                    )
                }
            }
        }

        // Persistent Pure-White Bottom Upload Mode Bar: MEDIA | CAMERA | TEXT (Instant 0ms in-place switching)
        if (!isRecording) {
            HorizontalDivider(color = StudioHairline, thickness = 1.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioWhite)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    (if (videosOnly) {
                        listOf(
                            Triple("media", "MEDIA", Icons.Default.PhotoLibrary),
                            Triple("camera", "CAMERA", Icons.Default.PhotoCamera)
                        )
                    } else {
                        listOf(
                            Triple("media", "MEDIA", Icons.Default.PhotoLibrary),
                            Triple("camera", "CAMERA", Icons.Default.PhotoCamera),
                            Triple("words", "TEXT", Icons.Default.TextFields)
                        )
                    }).forEach { (tabKey, tabLabel, tabIcon) ->
                        val isSelected = activeUploadTab == tabKey
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) StudioRed else StudioChipBg)
                                .border(
                                    1.dp,
                                    if (isSelected) StudioRed else StudioHairline,
                                    CircleShape
                                )
                                .clickable {
                                    if (activeUploadTab != tabKey) {
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                                        activeUploadTab = tabKey
                                    }
                                }
                                .testTag("camera_bottom_tab_$tabKey"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = tabIcon,
                                contentDescription = tabLabel,
                                tint = if (isSelected) Color.White else StudioInk,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = tabLabel,
                                color = if (isSelected) Color.White else StudioInk,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FacebookWordsComposer(
    text: String,
    onTextChange: (String) -> Unit,
    selectedBgKey: String,
    onSelectBgKey: (String) -> Unit,
    onClose: () -> Unit,
    onPublish: () -> Unit,
    onSwitchToQa: () -> Unit
) {
    val context = LocalContext.current
    val activePreset = remember(selectedBgKey) {
        WORDS_BG_PRESETS.firstOrNull { it.key == selectedBgKey } ?: WORDS_BG_PRESETS.first()
    }
    val canPost = text.trim().isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioWhite)
            .testTag("facebook_words_composer")
    ) {
        // White Top Header Bar: Close (X), "Create Post", and Red "Post" Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(48.dp)
                    .background(StudioChipBg, CircleShape)
                    .testTag("words_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close Text Composer",
                    tint = StudioInk
                )
            }

            Text(
                text = "Create Text Post",
                color = StudioInk,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold
            )

            Button(
                onClick = onPublish,
                enabled = canPost,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioRed,
                    contentColor = Color.White,
                    disabledContainerColor = StudioChipBg,
                    disabledContentColor = StudioInkMuted
                ),
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                modifier = Modifier
                    .height(40.dp)
                    .testTag("words_post_button")
            ) {
                Text(
                    text = "Post",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        HorizontalDivider(color = StudioHairline, thickness = 1.dp)

        // Mode Switcher: Text Post | Question & Answer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(StudioRed)
                    .testTag("text_mode_pill"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Text",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(StudioChipBg)
                    .border(1.dp, StudioHairline, CircleShape)
                    .clickable { onSwitchToQa() }
                    .testTag("qa_mode_pill"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Question & Answer",
                    color = StudioInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Facebook-Style Colored Background Card Container (starts with pre-picked color!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        brush = Brush.linearGradient(
                            colors = activePreset.colors,
                            start = Offset.Zero,
                            end = Offset(1000f, 1000f)
                        )
                    )
                    .border(1.dp, Color.Black.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 24.dp, vertical = 24.dp)
                    .testTag("words_colored_card"),
                contentAlignment = Alignment.Center
            ) {
                val dynamicFontSize = when {
                    text.length > 220 -> 18.sp
                    text.length > 110 -> 22.sp
                    else -> 26.sp
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = dynamicFontSize,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center,
                        lineHeight = (dynamicFontSize.value * 1.3f).sp
                    ),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("words_text_input"),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (text.isEmpty()) {
                                Text(
                                    text = "What's on your mind?",
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center
                                )
                            }
                            innerTextField()
                        }
                    }
                )

                Text(
                    text = "${text.length}/600",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Facebook-Style Background Color Picker Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Background Color",
                    color = StudioInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = activePreset.label,
                    color = StudioInkMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("words_color_picker_row")
            ) {
                items(WORDS_BG_PRESETS, key = { it.key }) { preset ->
                    val isSelected = preset.key == selectedBgKey
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                brush = Brush.linearGradient(
                                    colors = preset.colors,
                                    start = Offset.Zero,
                                    end = Offset(120f, 120f)
                                )
                            )
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) StudioInk else StudioHairline,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                onSelectBgKey(preset.key)
                            }
                            .testTag("words_color_${preset.key}"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Selected ${preset.label}",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingProgressBar(elapsedSecProvider: () -> Long) {
    val sec = elapsedSecProvider()
    LinearProgressIndicator(
        progress = { (sec.toFloat() / MAX_VIDEO_DURATION_SECONDS.toFloat()).coerceIn(0f, 1f) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .height(5.dp)
            .clip(CircleShape),
        color = StudioRed,
        trackColor = Color.White.copy(alpha = 0.28f)
    )
}

@Composable
private fun RecordingStatusLabel(
    isRecording: Boolean,
    isPaused: Boolean,
    currentMode: String,
    capturedPhotoCount: Int,
    elapsedSecProvider: () -> Long
) {
    val label = when {
        isRecording && isPaused -> "PAUSED  ${formatMinutesAndSeconds(elapsedSecProvider())} / 03:00"
        isRecording -> "${formatMinutesAndSeconds(elapsedSecProvider())} / 03:00"
        currentMode == "video" -> "00:00 / 03:00 MAX"
        capturedPhotoCount > 0 -> "$capturedPhotoCount PHOTO${if (capturedPhotoCount > 1) "S" else ""} CAPTURED"
        else -> "PHOTO"
    }
    Text(
        text = label,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold
    )
}

private fun formatMinutesAndSeconds(seconds: Long): String {
    val mins = seconds / 60L
    val secs = seconds % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
