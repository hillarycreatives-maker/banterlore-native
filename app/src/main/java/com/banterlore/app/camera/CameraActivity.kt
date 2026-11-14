package com.banterlore.app.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.banterlore.app.utils.HapticsHelper
import java.io.File

class CameraActivity : ComponentActivity() {

    private var cameraEngine: CameraEngine? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: false
        if (!cameraGranted) {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera || !hasAudio) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }

        val launchMode = intent.getStringExtra("launch_mode") ?: "video"

        setContent {
            MaterialTheme {
                CameraScreen(
                    launchMode = launchMode,
                    onClose = { finish() },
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
fun CameraScreen(
    launchMode: String,
    onClose: () -> Unit,
    onEngineReady: (CameraEngine) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    var isRecording by remember { mutableStateOf(false) }
    var isTorchOn by remember { mutableStateOf(false) }
    var engineRef by remember { mutableStateOf<CameraEngine?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                event == androidx.lifecycle.Lifecycle.Event.ON_STOP ||
                event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY
            ) {
                isTorchOn = false
                engineRef?.turnOffTorch { isTorchOn = false }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            isTorchOn = false
            engineRef?.turnOffTorch()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("camera_screen")
    ) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val engine = CameraEngine(ctx, lifecycleOwner, previewView)
                engine.startCamera {
                    engineRef = engine
                    onEngineReady(engine)
                }
                previewView
            },
            modifier = Modifier.fillMaxSize()
        )

        // Top controls: Close, Torch, Mode
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
            }

            Text(
                text = if (launchMode == "photo") "PHOTO" else "VIDEO",
                color = Color.White,
                fontSize = 14.sp,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )

            IconButton(
                onClick = {
                    engineRef?.toggleTorch { newState ->
                        isTorchOn = newState
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                    }
                },
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(
                    imageVector = if (isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                    contentDescription = "Flash",
                    tint = if (isTorchOn) Color(0xFFFFD700) else Color.White
                )
            }
        }

        // Bottom Controls: Shutter / Record + Flip camera
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 32.dp, start = 32.dp, end = 32.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(modifier = Modifier.size(48.dp))

            // Shutter Button
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (isRecording) Color(0xFFFE2C55) else Color.White)
                    .clickable {
                        val engine = engineRef ?: return@clickable
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.SHUTTER)
                        if (isRecording) {
                            engine.stopRecording()
                            isRecording = false
                            Toast.makeText(context, "Video recorded!", Toast.LENGTH_SHORT).show()
                            onClose()
                        } else {
                            val output = File(context.cacheDir, "rec_${System.currentTimeMillis()}.mp4")
                            engine.startRecording(output) {
                                // Recording events
                            }
                            isRecording = true
                        }
                    }
                    .testTag("camera_shutter_button")
            )

            // Flip Camera Button
            IconButton(
                onClick = {
                    isTorchOn = false
                    engineRef?.flipCamera()
                    HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                },
                modifier = Modifier
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(Icons.Default.Cameraswitch, contentDescription = "Flip", tint = Color.White)
            }
        }
    }
}
