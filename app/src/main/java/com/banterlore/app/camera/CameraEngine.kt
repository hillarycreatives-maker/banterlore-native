package com.banterlore.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.CamcorderProfile
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.banterlore.app.upload.Mp4FastStart
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private var imageCapture: ImageCapture? = null
    private var activeRecording: Recording? = null
    private val fallbackRecordingActive = AtomicBoolean(false)
    private val fallbackRecordingPaused = AtomicBoolean(false)
    private var fallbackRecordingThread: Thread? = null
    // Flashlight stays OFF until the user switches it ON, then persists until user toggles OFF or closes camera/app
    private var isTorchOn = false
    private var hardwareTorchActive = false
    private var photoFlashMode = ImageCapture.FLASH_MODE_OFF
    // Default to Front Camera as requested
    private var cameraLensFacing = CameraSelector.LENS_FACING_FRONT
    private var isPhotoMode = false
    // Default zoom preset is 0 (0x wide unzoomed view)
    private var currentZoomPreset: Int = 0
    private var onZoomChangedListener: ((Float, Float, Float) -> Unit)? = null
    private var isBound = false
    private val isReleased = AtomicBoolean(false)

    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var frontClarityEffect: FrontClarityCameraEffect? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        // Keep COMPATIBLE (TextureView) clipped cleanly in Compose so overlays never tear across tab switches
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView.clipChildren = true
        previewView.clipToOutline = true
    }

    fun startCamera(initialPhotoMode: Boolean = false, onReady: () -> Unit = {}) {
        isPhotoMode = initialPhotoMode
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                if (!isBound) {
                    bindCameraUseCases()
                }
                onReady()
            } catch (e: Exception) {
                Log.e("CameraEngine", "Failed to initialize ProcessCameraProvider", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun ensureCameraBound() {
        if (!isBound && cameraProvider != null) {
            bindCameraUseCases()
        }
    }

    fun setZoomObserver(listener: (current: Float, min: Float, max: Float) -> Unit) {
        onZoomChangedListener = listener
        notifyZoomState()
    }

    private fun notifyZoomState() {
        val state = cameraInfo?.zoomState?.value
        if (state != null) {
            val displayZoom = if (currentZoomPreset == 0) 0f else state.zoomRatio
            onZoomChangedListener?.invoke(displayZoom, 0f, state.maxZoomRatio.coerceAtLeast(4f))
        } else {
            onZoomChangedListener?.invoke(if (currentZoomPreset == 0) 0f else currentZoomPreset.toFloat(), 0f, 4f)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun <T> applyCamera2QualityOptions(
        extender: Camera2Interop.Extender<T>,
        lensFacing: Int,
        forVideo: Boolean,
        forStillPhoto: Boolean = false
    ) {
        CameraClarityProfile.applyCamera2ClarityOptions(
            context = context,
            extender = extender,
            lensFacing = lensFacing,
            forVideo = forVideo,
            forStillPhoto = forStillPhoto
        )
    }

    private fun releaseFrontClarityEffect() {
        try {
            frontClarityEffect?.release()
        } catch (_: Exception) {}
        frontClarityEffect = null
    }

    @SuppressLint("MissingPermission")
    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            isBound = false
            return
        }
        try {
            provider.unbindAll()
        } catch (_: Exception) {}
        releaseFrontClarityEffect()

        val lensToUse = if (hasCameraLens(provider, cameraLensFacing)) {
            cameraLensFacing
        } else if (hasCameraLens(provider, CameraSelector.LENS_FACING_BACK)) {
            CameraSelector.LENS_FACING_BACK.also { cameraLensFacing = it }
        } else {
            CameraSelector.LENS_FACING_FRONT.also { cameraLensFacing = it }
        }
        val isFront = lensToUse == CameraSelector.LENS_FACING_FRONT

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensToUse)
            .build()

        // Cap Preview cleanly to 1080p (instead of 12MP/4K HIGHEST_AVAILABLE_STRATEGY)
        // so the ISP & GPU stay silky smooth at locked 30fps with zero recording hiccups.
        val previewResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1080, 1920),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        // Crisp 1080p-1440p photo capture selector
        val photoResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1440, 2560),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        // 1. Smooth 1080p 16:9 Preview with Zero-Stutter FAST ISP + Front Face-Priority Tuning
        val previewBuilder = Preview.Builder()
            .setResolutionSelector(previewResolutionSelector)
        applyCamera2QualityOptions(
            extender = Camera2Interop.Extender(previewBuilder),
            lensFacing = lensToUse,
            forVideo = !isPhotoMode,
            forStillPhoto = false
        )
        val preview = previewBuilder
            .build()
            .apply {
                setSurfaceProvider(previewView.surfaceProvider)
            }

        // 2. Photo Capture (bound ONLY in Photo mode so Video mode never starves ISP bandwidth!)
        val imageCaptureBuilder = ImageCapture.Builder()
            .setResolutionSelector(photoResolutionSelector)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(94)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
        applyCamera2QualityOptions(
            extender = Camera2Interop.Extender(imageCaptureBuilder),
            lensFacing = lensToUse,
            forVideo = false,
            forStillPhoto = true
        )
        val newImageCapture = imageCaptureBuilder.build()

        // 3. Hardware VideoCapture (bound ONLY in Video mode for locked, zero-stutter 30fps recording!)
        val canUseHardwareVideoRecorder = !isPhotoMode && supportsCameraXVideoRecorder(provider, cameraSelector, lensToUse)

        // Real-time GPU Front-Camera Clarity & Low-Light Enhancement (automatic on Front Camera, off on Back)
        val shouldApplyFrontClarityGl = isFront && !isRunningOnEmulator()

        var bound = false
        if (canUseHardwareVideoRecorder) {
            try {
                // Prefer crisp HD (720p) -> FHD (1080p) at steady 2.8 Mbps H.264:
                // ~42% smaller files, fast upload, zero re-encode pass-through, and buffer-free mobile streaming
                val qualitySelector = QualitySelector.fromOrderedList(
                    listOf(Quality.HD, Quality.FHD, Quality.SD),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
                )
                val recorder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .setTargetVideoEncodingBitRate(2_800_000)
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                    .build()

                val stabilizationSupported = try {
                    val infoForSelector = cameraSelector.filter(provider.availableCameraInfos).firstOrNull()
                    !isFront && infoForSelector != null && Recorder.getVideoCapabilities(infoForSelector).isStabilizationSupported
                } catch (_: Throwable) {
                    false
                }

                val videoCaptureBuilder = VideoCapture.Builder(recorder)
                    .setTargetFrameRate(Range(24, 30))
                    .apply {
                        if (stabilizationSupported) {
                            setVideoStabilizationEnabled(true)
                        }
                    }
                applyCamera2QualityOptions(
                    extender = Camera2Interop.Extender(videoCaptureBuilder),
                    lensFacing = lensToUse,
                    forVideo = true,
                    forStillPhoto = false
                )
                val newVideoCapture = videoCaptureBuilder.build()

                // Try binding with zero-copy GPU Front Clarity Effect on Preview + VideoCapture
                if (shouldApplyFrontClarityGl) {
                    try {
                        val glProcessor = FrontClaritySurfaceProcessor(initialClarityEnabled = true)
                        val glEffect = FrontClarityCameraEffect(
                            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
                            glProcessor
                        )
                        val useCaseGroup = UseCaseGroup.Builder()
                            .addUseCase(preview)
                            .addUseCase(newVideoCapture)
                            .addEffect(glEffect)
                            .apply { previewView.viewPort?.let { setViewPort(it) } }
                            .build()
                        camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, useCaseGroup)
                        frontClarityEffect = glEffect
                        videoCapture = newVideoCapture
                        imageCapture = null
                        bound = true
                    } catch (glErr: Throwable) {
                        Log.w("CameraEngine", "Video GL clarity effect fallback to direct VideoCapture: ${glErr.message}")
                        releaseFrontClarityEffect()
                        try { provider.unbindAll() } catch (_: Exception) {}
                    }
                }

                if (!bound) {
                    camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        newVideoCapture
                    )
                    videoCapture = newVideoCapture
                    imageCapture = null
                    bound = true
                }
            } catch (videoBindErr: Exception) {
                Log.w("CameraEngine", "VideoCapture bind fallback: ${videoBindErr.message}")
                releaseFrontClarityEffect()
                videoCapture = null
                try { provider.unbindAll() } catch (_: Exception) {}
            }
        } else {
            videoCapture = null
        }

        if (!bound) {
            // Photo mode (or emulator fallback)
            if (shouldApplyFrontClarityGl) {
                try {
                    val glProcessor = FrontClaritySurfaceProcessor(initialClarityEnabled = true)
                    val glEffect = FrontClarityCameraEffect(CameraEffect.PREVIEW, glProcessor)
                    val useCaseGroup = UseCaseGroup.Builder()
                        .addUseCase(preview)
                        .addUseCase(newImageCapture)
                        .addEffect(glEffect)
                        .apply { previewView.viewPort?.let { setViewPort(it) } }
                        .build()
                    camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, useCaseGroup)
                    frontClarityEffect = glEffect
                    imageCapture = newImageCapture
                    bound = true
                } catch (glErr: Throwable) {
                    Log.w("CameraEngine", "Photo GL clarity effect fallback: ${glErr.message}")
                    releaseFrontClarityEffect()
                    try { provider.unbindAll() } catch (_: Exception) {}
                }
            }

            if (!bound) {
                try {
                    camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        newImageCapture
                    )
                    imageCapture = newImageCapture
                    bound = true
                } catch (imgBindErr: Exception) {
                    Log.w("CameraEngine", "Preview+ImageCapture bind fallback to Preview only: ${imgBindErr.message}")
                    try { provider.unbindAll() } catch (_: Exception) {}
                    try {
                        camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview)
                        imageCapture = null
                        bound = true
                    } catch (previewErr: Exception) {
                        Log.e("CameraEngine", "Failed to bind camera preview", previewErr)
                    }
                }
            }
        }

        isBound = bound
        if (bound) {
            cameraControl = camera?.cameraControl
            cameraInfo = camera?.cameraInfo
            // Preserve 0x wide unzoomed view on bind (NEVER zoom in to compensate for clarity!)
            applyZoomPresetInternal(currentZoomPreset)
            cameraInfo?.zoomState?.observe(lifecycleOwner) { z ->
                if (z != null) {
                    val displayZoom = if (currentZoomPreset == 0) 0f else z.zoomRatio
                    onZoomChangedListener?.invoke(displayZoom, 0f, z.maxZoomRatio.coerceAtLeast(4f))
                }
            }
            // Re-assert user's persistent flashlight toggle every time hardware camera opens
            cameraInfo?.cameraState?.observe(lifecycleOwner) { camState ->
                if (camState.type == CameraState.Type.OPEN && isTorchOn) {
                    reassertTorchIfNeeded()
                }
            }
            notifyZoomState()
            applyFlashAndExposureState()
            triggerCenterAutoFocus()
            initAudioEnhancements()
        }
    }

    private fun triggerCenterAutoFocus() {
        val ctrl = cameraControl ?: return
        if (isRunningOnEmulator()) return
        try {
            val w = previewView.width.takeIf { it > 0 } ?: 1080
            val h = previewView.height.takeIf { it > 0 } ?: 1920
            val factory = SurfaceOrientedMeteringPointFactory(w.toFloat(), h.toFloat())
            // Bias slightly above center (0.42f) on front camera where faces naturally sit
            val focusY = if (isFrontCamera()) h * 0.42f else h * 0.5f
            val action = FocusMeteringAction.Builder(
                factory.createPoint(w * 0.5f, focusY),
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
            )
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            ctrl.startFocusAndMetering(action)
        } catch (_: Exception) {}
    }

    private fun isRunningOnEmulator(): Boolean = CameraClarityProfile.isRunningOnEmulator()

    private fun supportsCameraXVideoRecorder(
        provider: ProcessCameraProvider,
        cameraSelector: CameraSelector,
        lensFacing: Int
    ): Boolean {
        if (isRunningOnEmulator()) {
            return false
        }
        // First trust CameraX's own hardware VideoCapabilities query so valid front cameras
        // are NEVER rejected into the stuttery main-thread software fallback recorder!
        try {
            val info = cameraSelector.filter(provider.availableCameraInfos).firstOrNull()
            if (info != null) {
                val supported = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
                if (supported.isNotEmpty()) {
                    return true
                }
            }
        } catch (_: Throwable) {}

        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            val targetFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            val camId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: return false
            val chars = manager.getCameraCharacteristics(camId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return false
            val recorderSizes = map.getOutputSizes(MediaRecorder::class.java)
            recorderSizes != null && recorderSizes.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasCameraLens(provider: ProcessCameraProvider, lensFacing: Int): Boolean {
        return try {
            provider.hasCamera(CameraSelector.Builder().requireLensFacing(lensFacing).build())
        } catch (_: Exception) {
            true
        }
    }

    private fun applyFlashAndExposureState() {
        if (isRunningOnEmulator()) return
        val ctrl = cameraControl ?: return
        val info = cameraInfo ?: return
        try {
            if (info.hasFlashUnit()) {
                ctrl.enableTorch(isTorchOn)
                hardwareTorchActive = isTorchOn
            } else {
                hardwareTorchActive = false
            }
            // Keep ImageCapture flash OFF while continuous torch is active so capture HAL doesn't shut off torch
            imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
            photoFlashMode = ImageCapture.FLASH_MODE_OFF

            // Automatic front-camera indoor brightness lift (~ +0.55 EV); neutral 0 EV on back camera
            CameraClarityProfile.applyExposureTuning(ctrl, info, isFront = isFrontCamera())
        } catch (e: Exception) {
            Log.w("CameraEngine", "Could not apply flash/exposure state: ${e.message}")
        }
    }

    fun reassertTorchIfNeeded() {
        if (!isTorchOn || isRunningOnEmulator()) return
        val ctrl = cameraControl ?: return
        val info = cameraInfo ?: return
        try {
            if (info.hasFlashUnit()) {
                hardwareTorchActive = true
                ctrl.enableTorch(true)
            }
        } catch (_: Exception) {}
    }

    fun setPhotoMode(photoMode: Boolean) {
        if (isPhotoMode == photoMode) return
        isPhotoMode = photoMode
        // Rebind to the mode-isolated pipeline (Video mode drops ImageCapture for 0-stutter recording;
        // Photo mode binds ImageCapture + preview). Never rebind mid-recording.
        if (!isRecording() && cameraProvider != null) {
            bindCameraUseCases()
        } else {
            reassertTorchIfNeeded()
        }
    }

    private fun initAudioEnhancements() {
        try {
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

    fun flipCamera(onFlipped: (isFront: Boolean) -> Unit = {}) {
        cameraLensFacing = if (cameraLensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        currentZoomPreset = 0
        bindCameraUseCases()
        onFlipped(isFrontCamera())
    }

    fun isFrontCamera(): Boolean = cameraLensFacing == CameraSelector.LENS_FACING_FRONT

    fun hasFlashUnit(): Boolean = cameraInfo?.hasFlashUnit() == true

    fun isTorchEnabled(): Boolean = isTorchOn

    fun setFlashEnabled(enabled: Boolean, onDone: (Boolean) -> Unit = {}) {
        isTorchOn = enabled
        photoFlashMode = ImageCapture.FLASH_MODE_OFF
        imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
        val ctrl = cameraControl
        val info = cameraInfo
        if (!isRunningOnEmulator() && ctrl != null && info != null && info.hasFlashUnit()) {
            hardwareTorchActive = isTorchOn
            ctrl.enableTorch(isTorchOn).addListener({
                applyFlashAndExposureState()
                onDone(isTorchOn)
            }, ContextCompat.getMainExecutor(context))
        } else {
            applyFlashAndExposureState()
            onDone(isTorchOn)
        }
    }

    fun toggleTorch(onSuccess: (Boolean) -> Unit) {
        setFlashEnabled(!isTorchOn, onSuccess)
    }

    fun cyclePhotoFlash(): Int {
        val next = !isTorchOn
        setFlashEnabled(next)
        return photoFlashMode
    }

    fun getPhotoFlashMode(): Int = photoFlashMode

    fun turnOffTorch(clearUserPreference: Boolean = false, onDone: () -> Unit = {}) {
        if (clearUserPreference) {
            isTorchOn = false
        }
        if (isRunningOnEmulator() || !hardwareTorchActive) {
            hardwareTorchActive = false
            onDone()
            return
        }
        val ctrl = cameraControl
        val info = cameraInfo
        if (ctrl != null && info != null && info.hasFlashUnit()) {
            try {
                hardwareTorchActive = false
                ctrl.enableTorch(false).addListener({
                    onDone()
                }, ContextCompat.getMainExecutor(context))
                return
            } catch (_: Exception) {}
        }
        onDone()
    }

    private fun applyZoomPresetInternal(preset: Int) {
        currentZoomPreset = preset
        val ctrl = cameraControl
        val state = cameraInfo?.zoomState?.value
        if (preset <= 0) {
            // 0x: Widest unzoomed view (minimum hardware zoom ratio + linearZoom = 0f)
            try {
                ctrl?.setLinearZoom(0f)
                if (state != null) {
                    ctrl?.setZoomRatio(state.minZoomRatio)
                }
            } catch (_: Exception) {}
            notifyZoomState()
            return
        }
        if (ctrl != null && state != null) {
            val minR = state.minZoomRatio
            val maxR = state.maxZoomRatio.coerceAtLeast(4f)
            val targetRatio = when (preset) {
                1 -> if (minR < 0.95f) 1.0f else (minR * 1.25f).coerceAtMost(maxR)
                2 -> 2.0f.coerceIn(minR, maxR)
                4 -> 4.0f.coerceIn(minR, maxR)
                else -> preset.toFloat().coerceIn(minR, maxR)
            }
            try {
                ctrl.setZoomRatio(targetRatio.coerceIn(state.minZoomRatio, state.maxZoomRatio))
            } catch (_: Exception) {}
        }
        notifyZoomState()
    }

    fun setZoomPreset(preset: Int) {
        applyZoomPresetInternal(preset)
    }

    fun getZoomPreset(): Int = currentZoomPreset

    fun setZoomRatio(ratio: Float) {
        if (ratio <= 0.1f) {
            applyZoomPresetInternal(0)
            return
        }
        currentZoomPreset = when {
            ratio < 0.5f -> 0
            ratio < 1.5f -> 1
            ratio < 3.0f -> 2
            else -> 4
        }
        val ctrl = cameraControl ?: return
        val state = cameraInfo?.zoomState?.value ?: return
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        try {
            ctrl.setZoomRatio(clamped)
        } catch (_: Exception) {}
        notifyZoomState()
    }

    fun multiplyZoom(scaleFactor: Float) {
        val state = cameraInfo?.zoomState?.value ?: return
        val next = (state.zoomRatio * scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
        currentZoomPreset = if (next <= state.minZoomRatio + 0.05f) 0 else 1
        try {
            cameraControl?.setZoomRatio(next)
        } catch (_: Exception) {}
        notifyZoomState()
    }

    fun focusAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int, onComplete: () -> Unit = {}) {
        val ctrl = cameraControl ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        val factory = SurfaceOrientedMeteringPointFactory(viewWidth.toFloat(), viewHeight.toFloat())
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
        )
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()

        try {
            val future = ctrl.startFocusAndMetering(action)
            future.addListener({
                onComplete()
            }, ContextCompat.getMainExecutor(context))
        } catch (_: Exception) {
            onComplete()
        }
    }

    private fun capturePreviewSnapshot(outputFile: File): Boolean {
        return try {
            val bmp = previewView.bitmap ?: return false
            outputFile.parentFile?.mkdirs()
            val maxDim = 2560
            val w = bmp.width.coerceAtLeast(1)
            val h = bmp.height.coerceAtLeast(1)
            val scaled = if (w > maxDim || h > maxDim) {
                val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
                Bitmap.createScaledBitmap(bmp, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
            } else {
                bmp
            }
            outputFile.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            outputFile.exists() && outputFile.length() > 0L
        } catch (_: Exception) {
            false
        }
    }

    private fun optimizeCapturedPhotoFile(file: File, applyFrontClarity: Boolean) {
        if (!file.exists() || file.length() <= 0L) return
        try {
            val exif = ExifInterface(file.absolutePath)
            val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val rawW = boundsOpts.outWidth
            val rawH = boundsOpts.outHeight
            if (rawW <= 0 || rawH <= 0) return

            // Crisp 1440px max dimension for instant feed loading + razor-sharp mobile clarity
            val maxDim = 1440
            val needsOrientationTransform = orientation != ExifInterface.ORIENTATION_NORMAL &&
                orientation != ExifInterface.ORIENTATION_UNDEFINED

            if (!applyFrontClarity && !needsOrientationTransform && rawW <= maxDim && rawH <= maxDim && file.length() <= 450_000L) {
                return
            }

            var sampleSize = 1
            while ((rawW / sampleSize) > maxDim * 2 && (rawH / sampleSize) > maxDim * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }

            val rotW = if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            ) decoded.height else decoded.width
            val rotH = if (rotW == decoded.height) decoded.width else decoded.height

            if (rotW > maxDim || rotH > maxDim) {
                val scale = minOf(maxDim.toFloat() / rotW, maxDim.toFloat() / rotH)
                matrix.postScale(scale, scale)
            }

            val orientedBmp = if (!matrix.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }

            // Apply automatic indoor front-camera face clarity enhancement on front photos
            val finalBmp = if (applyFrontClarity) {
                CameraClarityProfile.enhanceFrontPhotoBitmap(orientedBmp)
            } else {
                orientedBmp
            }

            val tmpFile = File(file.parentFile, "${file.name}.opt.tmp")
            FileOutputStream(tmpFile).use { fos ->
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 84, fos)
            }
            if (finalBmp !== orientedBmp) {
                try { finalBmp.recycle() } catch (_: Exception) {}
            }
            if (orientedBmp !== decoded) {
                try { orientedBmp.recycle() } catch (_: Exception) {}
            }
            try { decoded.recycle() } catch (_: Exception) {}

            if (tmpFile.exists() && tmpFile.length() > 0L) {
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            } else {
                tmpFile.delete()
            }
        } catch (e: Exception) {
            Log.w("CameraEngine", "Photo optimization notice: ${e.message}")
        }
    }

    private fun ensureFastStartMp4(file: File) {
        if (!file.exists() || file.length() < 64L) return
        val tmpFile = File(file.parentFile, "${file.name}.faststart.tmp")
        try {
            if (Mp4FastStart.optimize(file, tmpFile) && tmpFile.exists() && tmpFile.length() > 0L) {
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            } else {
                tmpFile.delete()
            }
        } catch (e: Exception) {
            Log.w("CameraEngine", "FastStart MP4 notice: ${e.message}")
            try { tmpFile.delete() } catch (_: Exception) {}
        }
    }

    fun takePhoto(
        outputFile: File,
        onSaved: (File) -> Unit,
        onError: (String) -> Unit
    ) {
        val cap = imageCapture
        if (cap == null) {
            if (capturePreviewSnapshot(outputFile)) {
                reassertTorchIfNeeded()
                onSaved(outputFile)
            } else {
                onError("Photo capture not ready")
            }
            return
        }
        outputFile.parentFile?.mkdirs()
        // Keep flashMode OFF while continuous torch is active so capture HAL never turns off user's flashlight
        cap.flashMode = ImageCapture.FLASH_MODE_OFF
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = isFrontCamera()
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outputFile)
            .setMetadata(metadata)
            .build()

        val wasFrontShot = isFrontCamera()
        cap.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    reassertTorchIfNeeded()
                    Thread {
                        optimizeCapturedPhotoFile(outputFile, applyFrontClarity = wasFrontShot)
                        mainHandler.post {
                            if (!isReleased.get()) {
                                reassertTorchIfNeeded()
                                onSaved(outputFile)
                            }
                        }
                    }.start()
                }

                override fun onError(exception: ImageCaptureException) {
                    reassertTorchIfNeeded()
                    // Fallback to direct viewfinder snapshot if hardware capture fails
                    if (capturePreviewSnapshot(outputFile)) {
                        onSaved(outputFile)
                    } else {
                        Log.e("CameraEngine", "Photo capture failed", exception)
                        onError(exception.message ?: "Failed to capture photo")
                    }
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun startRecording(
        outputFile: File,
        onPaused: () -> Unit = {},
        onResumed: () -> Unit = {},
        onFinalized: (Boolean) -> Unit
    ) {
        outputFile.parentFile?.mkdirs()
        reassertTorchIfNeeded()
        val cap = videoCapture
        if (cap != null) {
            val fileOutputOptions = FileOutputOptions.Builder(outputFile).build()
            var pending: PendingRecording = cap.output.prepareRecording(context, fileOutputOptions)
            pending = pending.withAudioEnabled()

            activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> reassertTorchIfNeeded()
                    is VideoRecordEvent.Pause -> onPaused()
                    is VideoRecordEvent.Resume -> {
                        reassertTorchIfNeeded()
                        onResumed()
                    }
                    is VideoRecordEvent.Finalize -> {
                        activeRecording = null
                        reassertTorchIfNeeded()
                        val ok = !event.hasError() && outputFile.exists() && outputFile.length() > 0L
                        if (ok) {
                            Thread {
                                ensureFastStartMp4(outputFile)
                                mainHandler.post {
                                    if (!isReleased.get()) {
                                        onFinalized(true)
                                    }
                                }
                            }.start()
                        } else {
                            if (!isReleased.get()) {
                                onFinalized(false)
                            }
                        }
                    }
                }
            }
            return
        }

        // Software MP4 encoder recording live frames from previewView.bitmap when device lacks EncoderProfiles
        startFallbackSoftwareRecording(outputFile, onFinalized)
    }

    private fun startFallbackSoftwareRecording(
        outputFile: File,
        onFinalized: (Boolean) -> Unit
    ) {
        fallbackRecordingActive.set(true)
        fallbackRecordingPaused.set(false)

        val latestFrameRef = java.util.concurrent.atomic.AtomicReference<Bitmap?>(null)

        val snapshotRunnable = object : Runnable {
            override fun run() {
                if (!fallbackRecordingActive.get()) return
                if (!fallbackRecordingPaused.get()) {
                    try {
                        val snap = previewView.bitmap
                        if (snap != null) {
                            latestFrameRef.set(snap)
                        }
                    } catch (_: Exception) {}
                }
                if (fallbackRecordingActive.get()) {
                    mainHandler.postDelayed(this, 33L)
                }
            }
        }
        mainHandler.post(snapshotRunnable)

        fallbackRecordingThread = Thread {
            val width = 540
            val height = 960
            val fps = 30
            val frameDurationUs = 1_000_000L / fps
            var codec: MediaCodec? = null
            var inputSurface: android.view.Surface? = null
            var trackFormat: MediaFormat? = null
            val encodedSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()

            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, 2_200_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = codec.createInputSurface()
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val bgPaint = Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, width.toFloat(), height.toFloat(),
                        Color.parseColor("#111827"), Color.parseColor("#1F2937"),
                        Shader.TileMode.CLAMP
                    )
                }
                var stopExtraFrames = 0

                fun drainEncoder(endOfStream: Boolean) {
                    if (endOfStream) {
                        try { codec.signalEndOfInputStream() } catch (_: Exception) {}
                    }
                    var emptyRetries = 0
                    val maxEmptyRetries = if (endOfStream) 25 else 0
                    while (true) {
                        val outIndex = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 20_000L else 0L)
                        if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                            if (!endOfStream || emptyRetries >= maxEmptyRetries) {
                                break
                            }
                            emptyRetries++
                        } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            trackFormat = codec.outputFormat
                        } else if (outIndex >= 0) {
                            emptyRetries = 0
                            val encodedData = codec.getOutputBuffer(outIndex)
                            if (encodedData != null) {
                                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                if (!isConfig && bufferInfo.size > 0) {
                                    encodedData.position(bufferInfo.offset)
                                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                    val bytes = ByteArray(bufferInfo.size)
                                    encodedData.get(bytes)
                                    val sampleInfo = MediaCodec.BufferInfo().apply {
                                        val sampleIdx = encodedSamples.size
                                        val ptsUs = sampleIdx.toLong() * frameDurationUs
                                        val flags = if (sampleIdx == 0) {
                                            bufferInfo.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                                        } else {
                                            bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                                        }
                                        set(0, bytes.size, ptsUs, flags)
                                    }
                                    encodedSamples.add(bytes to sampleInfo)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break
                            }
                        }
                    }
                }

                while (fallbackRecordingActive.get() || (encodedSamples.size < 6 && stopExtraFrames < 35)) {
                    if (!fallbackRecordingActive.get()) {
                        stopExtraFrames++
                    }
                    if (!fallbackRecordingPaused.get() || !fallbackRecordingActive.get()) {
                        val canvas = inputSurface.lockCanvas(null)
                        try {
                            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
                            val snap = latestFrameRef.get()
                            if (snap != null && !snap.isRecycled) {
                                val srcRatio = snap.width.toFloat() / snap.height.toFloat().coerceAtLeast(1f)
                                val dstRatio = width.toFloat() / height.toFloat()
                                val dstRect = if (srcRatio > dstRatio) {
                                    val scaledW = height * srcRatio
                                    val left = (width - scaledW) * 0.5f
                                    RectF(left, 0f, left + scaledW, height.toFloat())
                                } else {
                                    val scaledH = width / srcRatio
                                    val top = (height - scaledH) * 0.5f
                                    RectF(0f, top, width.toFloat(), top + scaledH)
                                }
                                canvas.drawBitmap(snap, null, dstRect, paint)
                            }
                        } finally {
                            inputSurface.unlockCanvasAndPost(canvas)
                        }
                        drainEncoder(endOfStream = false)
                    }
                    try {
                        Thread.sleep(if (fallbackRecordingActive.get()) (1000L / fps) else 20L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }

                drainEncoder(endOfStream = true)
            } catch (e: Exception) {
                Log.w("CameraEngine", "Fallback software recording encode error: ${e.message}")
            } finally {
                mainHandler.removeCallbacks(snapshotRunnable)
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                try { inputSurface?.release() } catch (_: Exception) {}
            }

            val finalFormat = trackFormat
            if (finalFormat != null && encodedSamples.size >= 2) {
                var muxer: MediaMuxer? = null
                var muxerStarted = false
                try {
                    outputFile.parentFile?.mkdirs()
                    if (outputFile.exists()) outputFile.delete()
                    muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    val trackIndex = muxer.addTrack(finalFormat)
                    muxer.start()
                    muxerStarted = true
                    for ((bytes, info) in encodedSamples) {
                        val byteBuf = java.nio.ByteBuffer.wrap(bytes)
                        muxer.writeSampleData(trackIndex, byteBuf, info)
                    }
                    muxer.stop()
                    muxerStarted = false
                } catch (muxErr: Exception) {
                    Log.w("CameraEngine", "MP4 muxing notice: ${muxErr.message}")
                } finally {
                    if (muxerStarted) {
                        try { muxer?.stop() } catch (_: Exception) {}
                    }
                    try { muxer?.release() } catch (_: Exception) {}
                }
            }

            val ok = outputFile.exists() && outputFile.length() > 0L
            if (ok && !isReleased.get()) {
                ensureFastStartMp4(outputFile)
            }
            mainHandler.post {
                if (!isReleased.get()) {
                    onFinalized(ok)
                }
            }
        }.apply {
            name = "BanterLoreFallbackRecorder"
            start()
        }
    }

    fun pauseRecording() {
        try {
            activeRecording?.pause()
        } catch (_: Exception) {}
        fallbackRecordingPaused.set(true)
    }

    fun resumeRecording() {
        try {
            activeRecording?.resume()
        } catch (_: Exception) {}
        fallbackRecordingPaused.set(false)
    }

    fun stopRecording() {
        try {
            activeRecording?.stop()
        } catch (_: Exception) {}
        activeRecording = null
        fallbackRecordingActive.set(false)
        fallbackRecordingPaused.set(false)
    }

    fun isRecording(): Boolean = activeRecording != null || fallbackRecordingActive.get()

    fun release() {
        isReleased.set(true)
        fallbackRecordingActive.set(false)
        fallbackRecordingPaused.set(false)
        try {
            activeRecording?.stop()
        } catch (_: Exception) {}
        activeRecording = null
        turnOffTorch(clearUserPreference = true)
        releaseFrontClarityEffect()
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {}
        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
        } catch (_: Exception) {}
    }
}
