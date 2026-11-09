package com.banterlore.app.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.banterlore.app.utils.HapticsHelper
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

class CameraActivity : ComponentActivity() {

    private var cameraEngine: CameraEngine? = null
    private var recordedOutputFile: File? = null
    private var cameraContentShown = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
        if (cameraGranted && audioGranted) {
            showCameraContent()
        } else {
            Toast.makeText(this, "Camera & Audio permissions are required to record video", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        checkAndRequestPermissions()
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.RECORD_AUDIO)
        }
        if (permissions.isEmpty()) showCameraContent()
        else permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun showCameraContent() {
        if (cameraContentShown || isFinishing) return
        cameraContentShown = true
        setContent {
            MaterialTheme {
                CameraScreen(
                    onClose = { finish() },
                    onRecordingCompleted = { file ->
                        val resultIntent = Intent().apply {
                            putExtra("video_path", file.absolutePath)
                            putExtra("video_uri", Uri.fromFile(file).toString())
                        }
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    }
                )
            }
        }
    }

    @Composable
    private fun CameraScreen(
        onClose: () -> Unit,
        onRecordingCompleted: (File) -> Unit
    ) {
        val context = LocalContext.current
        var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
        var isRecording by remember { mutableStateOf(false) }
        var isTorchOn by remember { mutableStateOf(false) }
        var isFrontCamera by remember { mutableStateOf(false) }
        var recordDurationSeconds by remember { mutableLongStateOf(0L) }
        var focusRingPosition by remember { mutableStateOf<Offset?>(null) }

        // Timer for recording duration
        LaunchedEffect(isRecording) {
            if (isRecording) {
                recordDurationSeconds = 0L
                while (isRecording) {
                    delay(1000L)
                    recordDurationSeconds++
                }
            } else {
                recordDurationSeconds = 0L
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ComposeColor.Black)
        ) {
            // Camera Preview View
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewViewRef = this
                        cameraEngine = CameraEngine(ctx, this@CameraActivity, this).apply {
                            startCamera()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            focusRingPosition = offset
                            previewViewRef?.let { pv ->
                                cameraEngine?.focusAt(offset.x, offset.y, pv.width, pv.height) {
                                    HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                }
                            }
                        }
                    }
            )

            // Animated Focus Ring on Tap
            focusRingPosition?.let { pos ->
                AnimatedFocusRing(
                    position = pos,
                    onDismiss = { focusRingPosition = null }
                )
            }

            // Top Control Bar (Close, Torch, Mode Header)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 40.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                        onClose()
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(ComposeColor.Black.copy(alpha = 0.5f))
                        .testTag("camera_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Camera",
                        tint = ComposeColor.White
                    )
                }

                if (isRecording) {
                    // Recording Timer Pill
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = ComposeColor.Red.copy(alpha = 0.85f),
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        val minutes = recordDurationSeconds / 60
                        val seconds = recordDurationSeconds % 60
                        Text(
                            text = String.format("%02d:%02d", minutes, seconds),
                            color = ComposeColor.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = ComposeColor.Black.copy(alpha = 0.4f),
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Text(
                            text = "1080p • 60/30 FPS • OIS",
                            color = ComposeColor.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // Torch Toggle Button (Only on back camera)
                IconButton(
                    onClick = {
                        cameraEngine?.toggleTorch { active ->
                            isTorchOn = active
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                        }
                    },
                    enabled = !isFrontCamera,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(ComposeColor.Black.copy(alpha = 0.5f))
                        .testTag("camera_torch_button")
                ) {
                    Icon(
                        imageVector = if (isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = "Toggle Torch",
                        tint = if (isTorchOn) ComposeColor.Yellow else ComposeColor.White
                    )
                }
            }

            // Bottom Control Bar (Shutter, Camera Switch)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 44.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Empty spacer or gallery shortcut placeholder
                    Spacer(modifier = Modifier.size(52.dp))

                    // Shutter Button
                    ShutterButton(
                        isRecording = isRecording,
                        onClick = {
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.SHUTTER)
                            if (!isRecording) {
                                val outputFile = File(
                                    cacheDir,
                                    "BanterLore_rec_${System.currentTimeMillis()}.mp4"
                                )
                                recordedOutputFile = outputFile
                                cameraEngine?.startRecording(outputFile) { event ->
                                    if (event is VideoRecordEvent.Finalize) {
                                        isRecording = false
                                        if (event.error == VideoRecordEvent.Finalize.ERROR_NONE) {
                                            onRecordingCompleted(outputFile)
                                        } else {
                                            Toast.makeText(context, "Recording failed: ${event.cause?.message}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                isRecording = true
                            } else {
                                cameraEngine?.stopRecording()
                                isRecording = false
                            }
                        }
                    )

                    // Flip Camera Button
                    IconButton(
                        onClick = {
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                            cameraEngine?.flipCamera()
                            isFrontCamera = cameraEngine?.isFrontCamera() == true
                            isTorchOn = false
                        },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(ComposeColor.Black.copy(alpha = 0.5f))
                            .testTag("camera_flip_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cameraswitch,
                            contentDescription = "Switch Camera",
                            tint = ComposeColor.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                cameraEngine?.release()
            }
        }
    }

    @Composable
    private fun ShutterButton(
        isRecording: Boolean,
        onClick: () -> Unit
    ) {
        val infiniteTransition = rememberInfiniteTransition(label = "pulse")
        val pulseScale by infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = if (isRecording) 1.15f else 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "shutter_pulse"
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(80.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                )
                .testTag("camera_shutter_button")
        ) {
            // Outer Ring
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .scale(pulseScale)
                    .border(4.dp, ComposeColor.White, CircleShape)
            )

            // Inner Core
            if (isRecording) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(ComposeColor.Red)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(ComposeColor.Red)
                )
            }
        }
    }

    @Composable
    private fun AnimatedFocusRing(
        position: Offset,
        onDismiss: () -> Unit
    ) {
        val scale = remember { Animatable(1.5f) }
        val alpha = remember { Animatable(1f) }

        LaunchedEffect(position) {
            scale.snapTo(1.5f)
            alpha.snapTo(1f)
            scale.animateTo(1.0f, tween(300, easing = FastOutSlowInEasing))
            delay(800)
            alpha.animateTo(0f, tween(300))
            onDismiss()
        }

        Box(
            modifier = Modifier
                .offset { IntOffset((position.x - 35.dp.toPx()).roundToInt(), (position.y - 35.dp.toPx()).roundToInt()) }
                .size(70.dp)
                .scale(scale.value)
                .border(2.dp, ComposeColor.Yellow.copy(alpha = alpha.value), CircleShape)
        )
    }
}
