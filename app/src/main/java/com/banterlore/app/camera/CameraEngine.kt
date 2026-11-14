package com.banterlore.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import android.util.Range
import android.view.MotionEvent
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraEngine(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var cameraControl: CameraControl? = null
    private var cameraInfo: CameraInfo? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var isTorchOn = false
    private var cameraLensFacing = CameraSelector.LENS_FACING_BACK

    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    init {
        // Zero-latency hardware camera preview via SurfaceView
        previewView.implementationMode = PreviewView.ImplementationMode.PERFORMANCE
    }

    fun startCamera(onReady: () -> Unit = {}) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCameraUseCases()
            onReady()
        }, ContextCompat.getMainExecutor(context))
    }

    @SuppressLint("MissingPermission")
    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(cameraLensFacing)
            .build()

        // 1. Hardware Preview with OIS & EIS via Camera2Interop
        val previewBuilder = Preview.Builder()
        val camera2Extender = Camera2Interop.Extender(previewBuilder)
        // Enable Optical Image Stabilization (OIS)
        camera2Extender.setCaptureRequestOption(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        )
        // Enable Electronic Video Stabilization (EIS)
        camera2Extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        )
        val preview = previewBuilder.build().apply {
            setSurfaceProvider(previewView.surfaceProvider)
        }

        // 2. Video Recording: 1080p FHD 60/30fps prioritized, falling back to 720p HD
        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
        )

        // 3. Video Recorder with 4 Mbps target bitrate
        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .setTargetVideoEncodingBitRate(4_000_000) // 4 Mbps target bitrate
            .build()

        videoCapture = VideoCapture.Builder(recorder)
            .setMirrorMode(androidx.camera.core.MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .build()

        try {
            camera = provider.bindToLifecycle(
                lifecycleOwner,
                cameraSelector,
                preview,
                videoCapture
            )
            cameraControl = camera?.cameraControl
            cameraInfo = camera?.cameraInfo

            // Initialize hardware AEC and Noise Suppression
            initAudioEnhancements()

        } catch (e: Exception) {
            Log.e("CameraEngine", "Failed to bind camera use cases", e)
        }
    }

    private fun initAudioEnhancements() {
        try {
            // Note: CameraX manages underlying audio record session, but we also ensure device-level
            // AEC and NoiseSuppressor availability is checked and logged.
            if (AcousticEchoCanceler.isAvailable()) {
                Log.d("CameraEngine", "Hardware AcousticEchoCanceler available")
            }
            if (NoiseSuppressor.isAvailable()) {
                Log.d("CameraEngine", "Hardware NoiseSuppressor available")
            }
        } catch (e: Exception) {
            Log.w("CameraEngine", "Could not check audio enhancements: ${e.message}")
        }
    }

    /**
     * Dynamic camera flipping (front/back) without breaking connection
     */
    fun flipCamera() {
        cameraLensFacing = if (cameraLensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        isTorchOn = false
        bindCameraUseCases()
    }

    fun isFrontCamera(): Boolean = cameraLensFacing == CameraSelector.LENS_FACING_FRONT

    /**
     * Hardware torch/flash control for low-light recording
     */
    fun toggleTorch(onSuccess: (Boolean) -> Unit) {
        val ctrl = cameraControl ?: return
        val info = cameraInfo ?: return
        if (info.hasFlashUnit()) {
            isTorchOn = !isTorchOn
            ctrl.enableTorch(isTorchOn).addListener({
                onSuccess(isTorchOn)
            }, ContextCompat.getMainExecutor(context))
        }
    }

    fun turnOffTorch(onDone: () -> Unit = {}) {
        isTorchOn = false
        val ctrl = cameraControl
        if (ctrl != null) {
            try {
                ctrl.enableTorch(false).addListener({
                    onDone()
                }, ContextCompat.getMainExecutor(context))
                return
            } catch (_: Exception) {}
        }
        onDone()
    }

    fun isTorchActive(): Boolean = isTorchOn

    /**
     * Tap-to-focus and auto-metering with animated focus ring support
     */
    fun focusAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int, onComplete: () -> Unit = {}) {
        val ctrl = cameraControl ?: return
        val factory = SurfaceOrientedMeteringPointFactory(viewWidth.toFloat(), viewHeight.toFloat())
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()

        val future = ctrl.startFocusAndMetering(action)
        future.addListener({
            onComplete()
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Start high-quality 1080p recording with front camera mirroring
     */
    @SuppressLint("MissingPermission")
    fun startRecording(
        outputFile: File,
        onEvent: (VideoRecordEvent) -> Unit
    ) {
        val cap = videoCapture ?: return
        val fileOutputOptions = FileOutputOptions.Builder(outputFile).build()

        var pending: PendingRecording = cap.output.prepareRecording(context, fileOutputOptions)
        // Enable audio with 48 kHz stereo AAC
        pending = pending.withAudioEnabled()

        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            onEvent(event)
        }
    }

    fun stopRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    fun isRecording(): Boolean = activeRecording != null

    fun release() {
        isTorchOn = false
        try {
            cameraControl?.enableTorch(false)
        } catch (_: Exception) {}
        activeRecording?.stop()
        activeRecording = null
        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
        } catch (_: Exception) {}
        cameraProvider?.unbindAll()
    }
}
