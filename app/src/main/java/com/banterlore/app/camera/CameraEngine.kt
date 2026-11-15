package com.banterlore.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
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
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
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
    private var imageCapture: ImageCapture? = null
    private var activeRecording: Recording? = null
    private var isTorchOn = true
    private var photoFlashMode = ImageCapture.FLASH_MODE_ON
    // Default to Front Camera as requested
    private var cameraLensFacing = CameraSelector.LENS_FACING_FRONT
    private var isPhotoMode = false
    private var canBindBothSimultaneously = true
    private var onZoomChangedListener: ((Float, Float, Float) -> Unit)? = null

    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    init {
        // Smooth hardware-accelerated TextureView mode for natural portrait rendering
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
    }

    fun startCamera(initialPhotoMode: Boolean = false, onReady: () -> Unit = {}) {
        isPhotoMode = initialPhotoMode
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCameraUseCases()
            onReady()
        }, ContextCompat.getMainExecutor(context))
    }

    fun setZoomObserver(listener: (current: Float, min: Float, max: Float) -> Unit) {
        onZoomChangedListener = listener
        notifyZoomState()
    }

    private fun notifyZoomState() {
        val state = cameraInfo?.zoomState?.value ?: return
        onZoomChangedListener?.invoke(state.zoomRatio, state.minZoomRatio, state.maxZoomRatio)
    }

    private fun <T> applyFaceDetailTuning(extender: Camera2Interop.Extender<T>) {
        try {
            extender.setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
            )
            extender.setCaptureRequestOption(
                CaptureRequest.EDGE_MODE,
                CaptureRequest.EDGE_MODE_HIGH_QUALITY
            )
            extender.setCaptureRequestOption(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
            )
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AWB_MODE,
                CaptureRequest.CONTROL_AWB_MODE_AUTO
            )
            extender.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
        } catch (e: Exception) {
            Log.w("CameraEngine", "Optional Camera2 tuning skipped: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val lensToUse = if (hasCameraLens(provider, cameraLensFacing)) {
            cameraLensFacing
        } else if (hasCameraLens(provider, CameraSelector.LENS_FACING_BACK)) {
            CameraSelector.LENS_FACING_BACK.also { cameraLensFacing = it }
        } else {
            CameraSelector.LENS_FACING_FRONT.also { cameraLensFacing = it }
        }

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensToUse)
            .build()

        // 1. Hardware Preview with OIS, EIS & High-Quality Face Noise Reduction / Edge Detail
        val previewBuilder = Preview.Builder()
        applyFaceDetailTuning(Camera2Interop.Extender(previewBuilder))
        val preview = previewBuilder.build().apply {
            setSurfaceProvider(previewView.surfaceProvider)
        }

        // 2. High-Definition Video Capture: 1080p FHD @ 12 Mbps H.264 for crystal-clear face details
        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
        )
        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .setTargetVideoEncodingBitRate(12_000_000)
            .build()

        val videoCaptureBuilder = VideoCapture.Builder(recorder)
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
        applyFaceDetailTuning(Camera2Interop.Extender(videoCaptureBuilder))
        val newVideoCapture = videoCaptureBuilder.build()

        // 3. Maximize-Quality Photo Capture (96% JPEG quality + high-quality face detail tuning)
        val imageCaptureBuilder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(96)
            .setFlashMode(photoFlashMode)
        applyFaceDetailTuning(Camera2Interop.Extender(imageCaptureBuilder))
        val newImageCapture = imageCaptureBuilder.build()

        var bound = false
        try {
            camera = provider.bindToLifecycle(
                lifecycleOwner,
                cameraSelector,
                preview,
                newImageCapture,
                newVideoCapture
            )
            imageCapture = newImageCapture
            videoCapture = newVideoCapture
            canBindBothSimultaneously = true
            bound = true
        } catch (allBindErr: Exception) {
            Log.w("CameraEngine", "Combined Preview+Image+Video bind unsupported on device; binding active mode pair", allBindErr)
            canBindBothSimultaneously = false
            provider.unbindAll()
            try {
                if (isPhotoMode) {
                    camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, newImageCapture)
                    imageCapture = newImageCapture
                    videoCapture = null
                } else {
                    camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, newVideoCapture)
                    videoCapture = newVideoCapture
                    imageCapture = null
                }
                bound = true
            } catch (pairErr: Exception) {
                Log.e("CameraEngine", "Failed to bind active camera use cases", pairErr)
            }
        }

        if (bound) {
            cameraControl = camera?.cameraControl
            cameraInfo = camera?.cameraInfo
            cameraInfo?.zoomState?.observe(lifecycleOwner) { z ->
                if (z != null) {
                    onZoomChangedListener?.invoke(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
                }
            }
            notifyZoomState()
            applyFlashAndExposureState()
            initAudioEnhancements()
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
        val ctrl = cameraControl ?: return
        val info = cameraInfo ?: return
        try {
            // Turn on physical torch if flash is enabled and the active camera has a flash unit
            if (info.hasFlashUnit()) {
                ctrl.enableTorch(isTorchOn)
            }
            // Gently brighten front camera exposure so facial features look luminous and smooth
            val expState = info.exposureState
            if (expState.isExposureCompensationSupported) {
                val range = expState.exposureCompensationRange
                val targetIndex = if (isFrontCamera() && isTorchOn) {
                    (range.upper / 3).coerceIn(range.lower, range.upper)
                } else {
                    0.coerceIn(range.lower, range.upper)
                }
                ctrl.setExposureCompensationIndex(targetIndex)
            }
        } catch (e: Exception) {
            Log.w("CameraEngine", "Could not apply flash/exposure state: ${e.message}")
        }
    }

    fun setPhotoMode(photoMode: Boolean) {
        if (isPhotoMode == photoMode) return
        isPhotoMode = photoMode
        if (!canBindBothSimultaneously || (photoMode && imageCapture == null) || (!photoMode && videoCapture == null)) {
            bindCameraUseCases()
        } else {
            applyFlashAndExposureState()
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
        bindCameraUseCases()
        onFlipped(isFrontCamera())
    }

    fun isFrontCamera(): Boolean = cameraLensFacing == CameraSelector.LENS_FACING_FRONT

    fun hasFlashUnit(): Boolean = cameraInfo?.hasFlashUnit() == true

    fun isTorchEnabled(): Boolean = isTorchOn

    fun setFlashEnabled(enabled: Boolean, onDone: (Boolean) -> Unit = {}) {
        isTorchOn = enabled
        photoFlashMode = if (enabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        imageCapture?.flashMode = photoFlashMode
        val ctrl = cameraControl
        val info = cameraInfo
        if (ctrl != null && info != null && info.hasFlashUnit()) {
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

    fun turnOffTorch(onDone: () -> Unit = {}) {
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

    fun setZoomRatio(ratio: Float) {
        val ctrl = cameraControl ?: return
        val state = cameraInfo?.zoomState?.value ?: return
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        ctrl.setZoomRatio(clamped)
    }

    fun multiplyZoom(scaleFactor: Float) {
        val state = cameraInfo?.zoomState?.value ?: return
        setZoomRatio(state.zoomRatio * scaleFactor)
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

        val future = ctrl.startFocusAndMetering(action)
        future.addListener({
            onComplete()
        }, ContextCompat.getMainExecutor(context))
    }

    fun takePhoto(
        outputFile: File,
        onSaved: (File) -> Unit,
        onError: (String) -> Unit
    ) {
        val cap = imageCapture
        if (cap == null) {
            onError("Photo capture not ready")
            return
        }
        outputFile.parentFile?.mkdirs()
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = isFrontCamera()
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outputFile)
            .setMetadata(metadata)
            .build()

        cap.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    onSaved(outputFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e("CameraEngine", "Photo capture failed", exception)
                    onError(exception.message ?: "Failed to capture photo")
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun startRecording(
        outputFile: File,
        onEvent: (VideoRecordEvent) -> Unit
    ) {
        val cap = videoCapture ?: return
        outputFile.parentFile?.mkdirs()
        val fileOutputOptions = FileOutputOptions.Builder(outputFile).build()

        var pending: PendingRecording = cap.output.prepareRecording(context, fileOutputOptions)
        pending = pending.withAudioEnabled()

        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                activeRecording = null
            }
            onEvent(event)
        }
    }

    fun pauseRecording() {
        try {
            activeRecording?.pause()
        } catch (_: Exception) {}
    }

    fun resumeRecording() {
        try {
            activeRecording?.resume()
        } catch (_: Exception) {}
    }

    fun stopRecording() {
        try {
            activeRecording?.stop()
        } catch (_: Exception) {}
        activeRecording = null
    }

    fun isRecording(): Boolean = activeRecording != null

    fun release() {
        try {
            cameraControl?.enableTorch(false)
        } catch (_: Exception) {}
        try {
            activeRecording?.stop()
        } catch (_: Exception) {}
        activeRecording = null
        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
        } catch (_: Exception) {}
        cameraProvider?.unbindAll()
    }
}
