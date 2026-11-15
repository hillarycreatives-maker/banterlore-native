package com.banterlore.app.camera

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.banterlore.app.utils.HapticsHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_VIDEO_DURATION_SECONDS = 180L // 3 minutes max

class CameraActivity : ComponentActivity() {

    private var cameraEngine: CameraEngine? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        if (!cameraGranted) {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_SHORT).show()
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera || !hasAudio) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }

        val launchMode = intent.getStringExtra("launch_mode")?.lowercase(Locale.US) ?: "video"

        setContent {
            MaterialTheme {
                CameraStudioScreen(
                    initialMode = if (launchMode == "photo" || launchMode == "photos") "photo" else "video",
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onComplete = { mediaType, files ->
                        val resultIntent = Intent().apply {
                            putExtra("media_type", mediaType)
                            putStringArrayListExtra("file_paths", ArrayList(files.map { it.absolutePath }))
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    },
                    onOpenOemCamera = { mode ->
                        val resultIntent = Intent().apply {
                            putExtra("open_oem_camera", mode)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    },
                    onSwitchUploadTab = { tabKey ->
                        val resultIntent = Intent().apply {
                            putExtra("switch_upload_tab", tabKey)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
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

    override fun onPause() {
        cameraEngine?.turnOffTorch()
        super.onPause()
    }

    override fun onStop() {
        cameraEngine?.turnOffTorch()
        super.onStop()
    }

    override fun onDestroy() {
        cameraEngine?.turnOffTorch()
        cameraEngine?.release()
        super.onDestroy()
    }
}

@Composable
fun CameraStudioScreen(
    initialMode: String,
    onCancel: () -> Unit,
    onComplete: (mediaType: String, files: List<File>) -> Unit,
    onOpenOemCamera: (mode: String) -> Unit,
    onSwitchUploadTab: (tabKey: String) -> Unit,
    onUpdateScreenBrightness: (boost: Boolean) -> Unit,
    onEngineReady: (CameraEngine) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val density = LocalDensity.current

    val capturesDir = remember {
        File(context.cacheDir, "native_captures").apply { mkdirs() }
    }

    var currentMode by remember { mutableStateOf(initialMode) } // "video" | "photo"
    var isRecording by remember { mutableStateOf(false) }
    var isPaused by remember { mutableStateOf(false) }
    var elapsedSec by remember { mutableLongStateOf(0L) }
    // Default to Front Camera + Flash/Fill-Light ON as requested
    var isFrontCamera by remember { mutableStateOf(true) }
    var isTorchOn by remember { mutableStateOf(true) }
    var engineRef by remember { mutableStateOf<CameraEngine?>(null) }

    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(4f) }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var shutterFlash by remember { mutableStateOf(false) }

    // Captured outputs
    val capturedPhotos = remember { mutableStateListOf<File>() }
    var focusedPhotoIndex by remember { mutableStateOf<Int?>(null) } // Non-null -> open full-screen Photo Focus Pager
    var reviewVideoFile by remember { mutableStateOf<File?>(null) } // Non-null -> open Video Review Player
    var pendingVideoFile by remember { mutableStateOf<File?>(null) }
    var isCapturingPhoto by remember { mutableStateOf(false) }

    // Boost front screen fill-light brightness when flash is ON and front camera is active
    LaunchedEffect(isTorchOn, isFrontCamera) {
        onUpdateScreenBrightness(isTorchOn && isFrontCamera)
    }

    // Recording duration clock with 3-minute (180s) maximum auto-stop
    LaunchedEffect(isRecording, isPaused) {
        if (isRecording && !isPaused) {
            while (isRecording && !isPaused) {
                delay(1000L)
                elapsedSec += 1L
                if (elapsedSec >= MAX_VIDEO_DURATION_SECONDS) {
                    Toast.makeText(context, "Maximum 3:00 video length reached", Toast.LENGTH_SHORT).show()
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

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                event == androidx.lifecycle.Lifecycle.Event.ON_STOP ||
                event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY
            ) {
                engineRef?.turnOffTorch()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            onUpdateScreenBrightness(false)
            engineRef?.turnOffTorch()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Hardware Back navigation handling across overlays
    BackHandler {
        when {
            focusedPhotoIndex != null -> focusedPhotoIndex = null
            reviewVideoFile != null -> {
                reviewVideoFile?.delete()
                reviewVideoFile = null
                elapsedSec = 0L
            }
            isRecording -> {
                engineRef?.stopRecording()
                isRecording = false
                isPaused = false
                elapsedSec = 0L
            }
            else -> onCancel()
        }
    }

    // Overlay 1: Full-screen Video Review Player
    val activeReviewVideo = reviewVideoFile
    if (activeReviewVideo != null) {
        VideoReviewOverlay(
            videoFile = activeReviewVideo,
            onRetake = {
                activeReviewVideo.delete()
                reviewVideoFile = null
                elapsedSec = 0L
            },
            onUseVideo = {
                onComplete("video", listOf(activeReviewVideo))
            }
        )
        return
    }

    // Overlay 2: Full-screen Photo Focus & Scroll Pager
    val startFocusIdx = focusedPhotoIndex
    if (startFocusIdx != null && capturedPhotos.isNotEmpty()) {
        PhotoFocusPagerOverlay(
            photos = capturedPhotos,
            initialIndex = startFocusIdx.coerceIn(0, capturedPhotos.lastIndex),
            onBackToCamera = { focusedPhotoIndex = null },
            onDeleteAt = { idx ->
                if (idx in capturedPhotos.indices) {
                    val removed = capturedPhotos.removeAt(idx)
                    try { removed.delete() } catch (_: Exception) {}
                }
                if (capturedPhotos.isEmpty()) {
                    focusedPhotoIndex = null
                }
            },
            onNext = {
                onComplete("photo", capturedPhotos.toList())
            }
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("camera_screen")
    ) {
        // Hardware CameraX Viewfinder with pinch-to-zoom & tap-to-focus
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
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
                    onEngineReady(engine)
                }
                previewView
            },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewfinderSize = it }
                .pointerInput(engineRef) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) {
                            engineRef?.multiplyZoom(zoom)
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

        // Front Camera Studio Soft Fill-Light Ring when Flashlight is ON
        if (isTorchOn && isFrontCamera) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(
                        width = 18.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                Color(0x66FFF8E7),
                                Color(0x44FFF8E7),
                                Color(0x66FFF8E7)
                            )
                        ),
                        shape = RoundedCornerShape(0.dp)
                    )
            )
        }

        // Tap-to-focus animated indicator ring
        focusPoint?.let { pt ->
            val halfPx = with(density) { 32.dp.toPx() }
            Box(
                modifier = Modifier
                    .offset { IntOffset((pt.x - halfPx).roundToInt(), (pt.y - halfPx).roundToInt()) }
                    .size(64.dp)
                    .border(2.dp, Color(0xFFFFD700), RoundedCornerShape(14.dp))
                    .background(Color(0x22FFD700), RoundedCornerShape(14.dp))
            )
        }

        // Brief shutter flash feedback (brighter when front flash is ON)
        val flashAlpha by animateFloatAsState(
            if (shutterFlash) (if (isTorchOn) 0.92f else 0.65f) else 0f,
            label = "shutterFlash"
        )
        if (flashAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFFBF2).copy(alpha = flashAlpha))
            )
        }

        // Top gradient scrim + controls + 3-minute recording timer & progress bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (isRecording) {
                LinearProgressIndicator(
                    progress = { (elapsedSec.toFloat() / MAX_VIDEO_DURATION_SECONDS.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .height(5.dp)
                        .clip(CircleShape),
                    color = Color(0xFFFE2C55),
                    trackColor = Color.White.copy(alpha = 0.22f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (isRecording) {
                            engineRef?.stopRecording()
                        }
                        onCancel()
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                        .testTag("camera_close_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Camera", tint = Color.White)
                }

                // Center status badge: Live Recording Timer (MM:SS / 03:00) OR Max 3m indicator
                Row(
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                        .border(
                            1.dp,
                            if (isRecording) Color(0xFFFE2C55).copy(alpha = 0.75f) else Color.White.copy(alpha = 0.18f),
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
                                    isRecording && isPaused -> Color(0xFFFFC107)
                                    isRecording -> Color(0xFFFE2C55)
                                    currentMode == "video" -> Color(0xFFFE2C55)
                                    else -> Color(0xFF10B981)
                                }
                            )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isRecording && isPaused -> "PAUSED  ${formatMinutesAndSeconds(elapsedSec)} / 03:00"
                            isRecording -> "${formatMinutesAndSeconds(elapsedSec)} / 03:00"
                            currentMode == "video" -> "00:00 / 03:00 MAX"
                            else -> "HD PHOTO STUDIO"
                        },
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // System OEM Camera shortcut button
                    if (!isRecording && capturedPhotos.isEmpty()) {
                        IconButton(
                            onClick = { onOpenOemCamera(currentMode) },
                            modifier = Modifier
                                .size(44.dp)
                                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                .testTag("camera_oem_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoCamera,
                                contentDescription = "Open Phone Camera App",
                                tint = Color.White
                            )
                        }
                    }

                    // Flash / Torch button (ON by default)
                    IconButton(
                        onClick = {
                            val eng = engineRef ?: return@IconButton
                            eng.toggleTorch { newState -> isTorchOn = newState }
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                        },
                        modifier = Modifier
                            .size(44.dp)
                            .background(
                                if (isTorchOn) Color(0x33FFD700) else Color.Black.copy(alpha = 0.55f),
                                CircleShape
                            )
                            .border(
                                1.dp,
                                if (isTorchOn) Color(0xFFFFD700).copy(alpha = 0.7f) else Color.Transparent,
                                CircleShape
                            )
                            .testTag("camera_flash_button")
                    ) {
                        val icon = if (isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff
                        val tint = if (isTorchOn) Color(0xFFFFD700) else Color.White
                        Icon(icon, contentDescription = "Flash Control", tint = tint)
                    }
                }
            }
        }

        // Bottom Controls + Two Mode Buttons (VIDEO | PHOTO) + Persistent Bottom Titles (MEDIA | CAMERA | WORDS)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f))
                    )
                )
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Zoom Quick Pills (0.6x if wide angle exists, 1x, 2x)
            val zoomStops = remember(minZoomRatio, maxZoomRatio) {
                buildList {
                    if (minZoomRatio < 0.85f) add(minZoomRatio)
                    add(1.0f)
                    if (maxZoomRatio >= 2.0f) add(2.0f)
                    if (maxZoomRatio >= 4.0f) add(4.0f)
                }
            }
            Row(
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                zoomStops.forEach { stop ->
                    val isNear = kotlin.math.abs(zoomRatio - stop) < 0.25f
                    val label = if (stop < 1f) String.format(Locale.US, "%.1fx", stop) else "${stop.roundToInt()}x"
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isNear) Color(0xFFFFD700) else Color.White.copy(alpha = 0.12f))
                            .clickable { engineRef?.setZoomRatio(stop) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (isNear) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Multi-Photo Captured Thumbnail Strip + Next Button (in Photo Mode)
            AnimatedVisibility(
                visible = currentMode == "photo" && capturedPhotos.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${capturedPhotos.size} ${if (capturedPhotos.size == 1) "Photo" else "Photos"} · Tap to focus & review",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Button(
                            onClick = { focusedPhotoIndex = 0 },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFFE2C55),
                                contentColor = Color.White
                            ),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            modifier = Modifier
                                .height(38.dp)
                                .testTag("camera_photos_next_button")
                        ) {
                            Text(
                                text = "Review & Next (${capturedPhotos.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("captured_photos_list")
                    ) {
                        itemsIndexed(capturedPhotos, key = { _, f -> f.absolutePath }) { idx, file ->
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                                    .clickable { focusedPhotoIndex = idx }
                            ) {
                                AsyncImage(
                                    model = file,
                                    contentDescription = "Captured photo ${idx + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp)
                                        .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = "${idx + 1}",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xCCDC2626))
                                        .clickable {
                                            capturedPhotos.removeAt(idx)
                                            try { file.delete() } catch (_: Exception) {}
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Remove photo ${idx + 1}",
                                        tint = Color.White,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Two Camera Options at the Bottom: RECORD VIDEO | TAKE PHOTO
            if (!isRecording) {
                Row(
                    modifier = Modifier
                        .padding(bottom = 12.dp)
                        .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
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
                                .background(if (selected) Color(0xFFFE2C55) else Color.Transparent)
                                .clickable {
                                    if (currentMode != modeKey) {
                                        currentMode = modeKey
                                        engineRef?.setPhotoMode(modeKey == "photo")
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                                    }
                                }
                                .padding(horizontal = 18.dp, vertical = 8.dp)
                                .testTag("camera_mode_$modeKey"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = modeIcon,
                                contentDescription = label,
                                tint = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = label,
                                color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Main Action Controls Row (Pause/Inspect | Shutter | Flip Camera)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left action slot: Pause/Resume when recording Video OR open Focus View in Photo mode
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
                                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                                .testTag("camera_pause_resume_button")
                        ) {
                            Icon(
                                imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isPaused) "Resume Recording" else "Pause Recording",
                                tint = Color.White
                            )
                        }
                    } else if (currentMode == "photo" && capturedPhotos.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                                .clickable { focusedPhotoIndex = capturedPhotos.lastIndex }
                                .testTag("camera_inspect_latest_button")
                        ) {
                            AsyncImage(
                                model = capturedPhotos.last(),
                                contentDescription = "Focus captured photos",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .background(Color(0xFFFE2C55), RoundedCornerShape(topStart = 6.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "${capturedPhotos.size}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Center Shutter / Record Button
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(6.dp)
                        .clip(if (isRecording) RoundedCornerShape(16.dp) else CircleShape)
                        .background(
                            when {
                                currentMode == "photo" -> if (isCapturingPhoto) Color.White.copy(alpha = 0.6f) else Color.White
                                isRecording -> Color(0xFFFE2C55)
                                else -> Color(0xFFFE2C55)
                            }
                        )
                        .clickable(enabled = !isCapturingPhoto) {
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
                                    eng.stopRecording()
                                    isRecording = false
                                    isPaused = false
                                } else {
                                    elapsedSec = 0L
                                    val outVid = File(capturesDir, "bl_video_${System.currentTimeMillis()}.mp4")
                                    pendingVideoFile = outVid
                                    isRecording = true
                                    isPaused = false
                                    eng.startRecording(outVid) { event ->
                                        when (event) {
                                            is VideoRecordEvent.Pause -> isPaused = true
                                            is VideoRecordEvent.Resume -> isPaused = false
                                            is VideoRecordEvent.Finalize -> {
                                                isRecording = false
                                                isPaused = false
                                                if (!event.hasError() && outVid.exists() && outVid.length() > 0L) {
                                                    reviewVideoFile = outVid
                                                } else {
                                                    try { outVid.delete() } catch (_: Exception) {}
                                                    Toast.makeText(context, "Could not save recorded video", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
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
                    }
                }

                // Right slot: Flip Camera (Front <-> Back)
                IconButton(
                    onClick = {
                        engineRef?.flipCamera { front ->
                            isFrontCamera = front
                        }
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                    },
                    modifier = Modifier
                        .size(50.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                        .testTag("camera_flip_button")
                ) {
                    Icon(Icons.Default.Cameraswitch, contentDescription = "Switch Camera", tint = Color.White)
                }
            }

            // Persistent Bottom Upload Mode Bar: MEDIA | CAMERA | WORDS (Tap-only, never triggered by hand hover)
            if (!isRecording) {
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xEA0B0F17))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 1. MEDIA Button
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                .clickable {
                                    HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                                    onSwitchUploadTab("media")
                                }
                                .testTag("camera_bottom_tab_media"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = "Media",
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "MEDIA",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 2. CAMERA Button (Active)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFE2C55))
                                .border(1.dp, Color(0xFFFE2C55), CircleShape)
                                .testTag("camera_bottom_tab_camera"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoCamera,
                                contentDescription = "Camera",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "CAMERA",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }

                        // 3. WORDS Button
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                .clickable {
                                    HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                                    onSwitchUploadTab("words")
                                }
                                .testTag("camera_bottom_tab_words"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.TextFields,
                                contentDescription = "Words",
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "WORDS",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun PhotoFocusPagerOverlay(
    photos: List<File>,
    initialIndex: Int,
    onBackToCamera: () -> Unit,
    onDeleteAt: (Int) -> Unit,
    onNext: () -> Unit
) {
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { photos.size })
    val coroutineScope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("photo_focus_overlay")
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val file = photos.getOrNull(page)
            if (file != null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AsyncImage(
                        model = file,
                        contentDescription = "Focused photo ${page + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // Top Bar: Add More, Counter, Delete Focused Photo
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onBackToCamera)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AddAPhoto, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add More", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }

            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = CircleShape
            ) {
                Text(
                    text = "${(pagerState.currentPage + 1).coerceAtMost(photos.size)} / ${photos.size}",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }

            IconButton(
                onClick = { onDeleteAt(pagerState.currentPage) },
                modifier = Modifier
                    .size(44.dp)
                    .background(Color(0xCCDC2626), CircleShape)
                    .testTag("photo_focus_delete_button")
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Remove Photo", tint = Color.White)
            }
        }

        // Bottom Thumbnail Sync Strip & Next -> Photo Final Page
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.78f))
                .navigationBarsPadding()
                .padding(top = 12.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(photos, key = { _, f -> f.absolutePath }) { idx, file ->
                    val focused = idx == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .size(if (focused) 66.dp else 56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = if (focused) 2.5.dp else 1.dp,
                                color = if (focused) Color(0xFFFE2C55) else Color.White.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .alpha(if (focused) 1f else 0.65f)
                            .clickable {
                                coroutineScope.launch { pagerState.animateScrollToPage(idx) }
                            }
                    ) {
                        AsyncImage(
                            model = file,
                            contentDescription = "Thumbnail ${idx + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onBackToCamera,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White.copy(alpha = 0.14f),
                        contentColor = Color.White
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Camera", fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = onNext,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFE2C55),
                        contentColor = Color.White
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .weight(1.6f)
                        .height(48.dp)
                        .testTag("photo_focus_next_button")
                ) {
                    Text("Next (${photos.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun VideoReviewOverlay(
    videoFile: File,
    onRetake: () -> Unit,
    onUseVideo: () -> Unit
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(false) }

    val exoPlayer = remember(videoFile) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
            repeatMode = Player.REPEAT_MODE_ALL
            prepare()
            playWhenReady = true
        }
    }

    LaunchedEffect(isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    DisposableEffect(videoFile) {
        onDispose {
            try {
                exoPlayer.stop()
                exoPlayer.release()
            } catch (_: Exception) {}
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("video_review_overlay")
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onRetake,
                modifier = Modifier
                    .size(44.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Retake", tint = Color.White)
            }

            Text(
                text = "PREVIEW",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )

            IconButton(
                onClick = { isMuted = !isMuted },
                modifier = Modifier
                    .size(44.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                    tint = Color.White
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.72f))
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onRetake,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.16f),
                    contentColor = Color.White
                ),
                shape = CircleShape,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .testTag("video_review_retake_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Retake", fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = onUseVideo,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFE2C55),
                    contentColor = Color.White
                ),
                shape = CircleShape,
                modifier = Modifier
                    .weight(1.4f)
                    .height(50.dp)
                    .testTag("video_review_next_button")
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Next", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

private fun formatMinutesAndSeconds(totalSeconds: Long): String {
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
