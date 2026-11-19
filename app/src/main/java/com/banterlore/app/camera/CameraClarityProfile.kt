package com.banterlore.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Log
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Unified BanterLore Camera Clarity & Smooth-Capture Profile.
 *
 * Shared across BOTH CameraEngine (Posts / Photos / Videos) and NativeLiveBroadcaster (Livestream)
 * so every camera surface in BanterLore delivers:
 *  1. Crystal-clear, well-lit faces on the front camera in normal and dim indoor room light
 *     (automatic — no manual filter picker, and preserves 0x wide unzoomed framing).
 *  2. Zero-stutter, zero-hang smooth 30fps video capture by keeping repeating ISP passes in
 *     FAST mode (never HIGH_QUALITY on video/preview, which stalls Android Camera2 HALs) and
 *     selecting steady 24-30fps AE target ranges.
 *  3. Hardware antibanding (kills 50/60Hz indoor room-light flicker) and face-priority AE/AWB.
 */
object CameraClarityProfile {

    private const val TAG = "CameraClarityProfile"

    /** Gentle indoor front-camera exposure lift in EV (~ +0.55 EV) — brightens faces without clipping highlights. */
    const val FRONT_INDOOR_EV_BOOST = 0.55f

    /**
     * Resolves the best primary Camera2 camera ID for the requested lens facing.
     */
    fun findCameraId(context: Context, isFront: Boolean): String? {
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
            val targetFacing = if (isFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Picks the smoothest AE FPS range for video/live streaming so indoor room lighting
     * never drops the sensor down to 10-15fps stuttering shutter speeds.
     */
    fun pickSmoothVideoFpsRange(chars: CameraCharacteristics): Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        if (ranges.isEmpty()) return null

        // 1. Prefer [24, 30] — gives a little low-light headroom while staying silky smooth (no 10fps stutter!)
        ranges.firstOrNull { it.lower in 24..25 && it.upper == 30 }?.let { return it }
        // 2. Next prefer locked [30, 30]
        ranges.firstOrNull { it.lower == 30 && it.upper == 30 }?.let { return it }
        // 3. Next prefer any range capping at 30fps with min >= 20fps
        ranges.filter { it.upper == 30 && it.lower >= 20 }
            .maxByOrNull { it.lower }?.let { return it }
        // 4. Fallback to highest-floor 30fps range (at least 15fps floor)
        ranges.filter { it.upper in 28..31 && it.lower >= 15 }
            .maxByOrNull { it.lower }?.let { return it }

        return null
    }

    /**
     * Computes a safe, hardware-clamped exposure compensation index for front vs back camera.
     * Front camera receives a subtle automatic indoor brightness lift (~ +0.55 EV);
     * Back camera remains at neutral 0 EV.
     */
    fun computeExposureCompensationIndex(
        cameraInfo: CameraInfo,
        isFront: Boolean
    ): Int? {
        val expState = cameraInfo.exposureState
        if (!expState.isExposureCompensationSupported) return null
        val range = expState.exposureCompensationRange
        if (!isFront) {
            return 0.coerceIn(range.lower, range.upper)
        }
        val step = expState.exposureCompensationStep.toFloat()
        if (step <= 0f) return 0.coerceIn(range.lower, range.upper)
        val desiredSteps = (FRONT_INDOOR_EV_BOOST / step).roundToInt().coerceIn(1, 3)
        return desiredSteps.coerceIn(range.lower, range.upper)
    }

    /**
     * Applies Camera2 ISP clarity, face-priority metering, indoor antibanding, and zero-stutter
     * frame-rate options to a CameraX Preview, VideoCapture, or ImageCapture builder.
     *
     * CRITICAL:
     * - For repeating streams (`forStillPhoto == false`), NEVER request EDGE_MODE_HIGH_QUALITY
     *   or NOISE_REDUCTION_MODE_HIGH_QUALITY — those force multi-pass HAL stalls that freeze/stutter
     *   video recordings! Use FAST modes for smooth 30fps capture.
     * - For still captures (`forStillPhoto == true`), HIGH_QUALITY is safe and sharpens photos.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun <T> applyCamera2ClarityOptions(
        context: Context,
        extender: Camera2Interop.Extender<T>,
        lensFacing: Int,
        forVideo: Boolean,
        forStillPhoto: Boolean = false
    ) {
        if (isRunningOnEmulator()) return
        val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
        try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val camId = findCameraId(context, isFront) ?: return
            val chars = manager.getCameraCharacteristics(camId)

            // 1. Autofocus: continuous video for smooth recording, continuous picture for stills
            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
            val desiredAf = if (forVideo) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            if (desiredAf in afModes) {
                extender.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, desiredAf)
            } else if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes) {
                extender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                )
            }

            // 2. Indoor Antibanding (eliminates room LED/fluorescent flicker & dark horizontal bands)
            val antibandingModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: intArrayOf()
            if (CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO in antibandingModes) {
                extender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                    CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
                )
            }

            // 3. Front-Camera Face-Priority Metering (meters exposure & white balance directly on the face)
            if (isFront) {
                val faceModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: intArrayOf()
                when {
                    CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE in faceModes ->
                        extender.setCaptureRequestOption(
                            CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                            CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
                        )
                    CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL in faceModes ->
                        extender.setCaptureRequestOption(
                            CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                            CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
                        )
                }

                val sceneModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES) ?: intArrayOf()
                if (CaptureRequest.CONTROL_SCENE_MODE_FACE_PRIORITY in sceneModes) {
                    extender.setCaptureRequestOption(
                        CaptureRequest.CONTROL_MODE,
                        CaptureRequest.CONTROL_MODE_USE_SCENE_MODE
                    )
                    extender.setCaptureRequestOption(
                        CaptureRequest.CONTROL_SCENE_MODE,
                        CaptureRequest.CONTROL_SCENE_MODE_FACE_PRIORITY
                    )
                }
            }

            // 4. ISP Edge / Noise Reduction / Aberration:
            //    FAST for Preview & Video (zero frame drops / zero recording stalls!)
            //    HIGH_QUALITY only for single-shot ImageCapture stills.
            val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
            val desiredEdge = if (forStillPhoto) CaptureRequest.EDGE_MODE_HIGH_QUALITY else CaptureRequest.EDGE_MODE_FAST
            if (desiredEdge in edgeModes) {
                extender.setCaptureRequestOption(CaptureRequest.EDGE_MODE, desiredEdge)
            }

            val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
            val desiredNr = if (forStillPhoto) CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY else CaptureRequest.NOISE_REDUCTION_MODE_FAST
            if (desiredNr in nrModes) {
                extender.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, desiredNr)
            }

            val aberrationModes = chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: intArrayOf()
            val desiredAberr = if (forStillPhoto) {
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
            } else {
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST
            }
            if (desiredAberr in aberrationModes) {
                extender.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, desiredAberr)
            }

            // 5. Steady Smooth FPS Range for Video & Preview (prevents dim-room 10fps stutter!)
            if (!forStillPhoto) {
                pickSmoothVideoFpsRange(chars)?.let { fpsRange ->
                    extender.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
            }

            // 6. Video Stabilization: keep ON for back camera; avoid front-camera software EIS stalls
            if (forVideo && !isFront) {
                val stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
                if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabModes) {
                    extender.setCaptureRequestOption(
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Camera2 clarity tuning notice: ${t.message}")
        }
    }

    /**
     * Applies front-camera indoor exposure boost on a bound CameraX CameraControl.
     */
    fun applyExposureTuning(cameraControl: CameraControl?, cameraInfo: CameraInfo?, isFront: Boolean) {
        if (isRunningOnEmulator() || cameraControl == null || cameraInfo == null) return
        try {
            val targetIdx = computeExposureCompensationIndex(cameraInfo, isFront) ?: return
            cameraControl.setExposureCompensationIndex(targetIdx)
        } catch (e: Exception) {
            Log.w(TAG, "Exposure tuning notice: ${e.message}")
        }
    }

    /**
     * Applies automatic low-light shadow lift + natural face clarity enhancement to captured
     * front-camera still photos so selfies match the crystal-clear live preview in normal and
     * dim indoor room light.
     *
     * Uses a precomputed 256-entry filmic tone LUT (fast, O(n), ~15ms on 1440px bitmap) with
     * gentle adaptive strength based on image luminance: bright sunlit scenes stay natural,
     * while dim indoor room shots receive clean face visibility without washed-out highlights.
     */
    fun enhanceFrontPhotoBitmap(source: Bitmap): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
        return try {
            val w = source.width
            val h = source.height
            val pixels = IntArray(w * h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)

            // 1. Sample average scene luminance (stride 8 for <2ms speed)
            var lumaSum = 0.0
            var sampleCount = 0
            val stride = 8
            var idx = 0
            while (idx < pixels.size) {
                val c = pixels[idx]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                lumaSum += (0.299 * r + 0.587 * g + 0.114 * b)
                sampleCount++
                idx += stride
            }
            val avgLuma = if (sampleCount > 0) (lumaSum / sampleCount / 255.0).toFloat() else 0.45f

            // Adaptive indoor clarity strength: stronger in dim room light (avgLuma < 0.42),
            // subtle & crisp in well-lit rooms (avgLuma 0.45..0.68), minimal in bright outdoors.
            val liftStrength = when {
                avgLuma < 0.28f -> 0.34f
                avgLuma < 0.45f -> 0.25f
                avgLuma < 0.62f -> 0.16f
                else -> 0.08f
            }
            val contrastStrength = 0.10f

            // 2. Build 256-entry per-channel filmic shadow-lift + clarity LUT
            val lutR = IntArray(256)
            val lutG = IntArray(256)
            val lutB = IntArray(256)
            for (v in 0..255) {
                val x = v / 255.0f
                // Filmic toe lift: lifts shadows & midtones smoothly while preserving highlights near 1.0
                val shadowWeight = (1.0f - x).pow(1.65f)
                var y = (x + shadowWeight * liftStrength * (0.45f + 0.55f * x)).coerceIn(0f, 1f)
                // Gentle midtone S-curve micro-contrast so faces look crisp, never flat/hazy
                val sCurve = y * y * (3f - 2f * y)
                y = (y * (1f - contrastStrength) + sCurve * contrastStrength).coerceIn(0f, 1f)

                // Subtle warm natural skin clarity balance (reduces indoor grey/green cast)
                val rOut = (y * 1.022f).coerceIn(0f, 1f)
                val gOut = (y * 1.004f).coerceIn(0f, 1f)
                val bOut = (y * 0.988f).coerceIn(0f, 1f)

                lutR[v] = (rOut * 255f + 0.5f).toInt().coerceIn(0, 255)
                lutG[v] = (gOut * 255f + 0.5f).toInt().coerceIn(0, 255)
                lutB[v] = (bOut * 255f + 0.5f).toInt().coerceIn(0, 255)
            }

            // 3. Apply LUT in-place
            for (i in pixels.indices) {
                val c = pixels[i]
                val a = c and 0xFF000000.toInt()
                val r = lutR[(c ushr 16) and 0xFF]
                val g = lutG[(c ushr 8) and 0xFF]
                val b = lutB[c and 0xFF]
                pixels[i] = a or (r shl 16) or (g shl 8) or b
            }

            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.setPixels(pixels, 0, w, 0, 0, w, h)
            out
        } catch (t: Throwable) {
            Log.w(TAG, "Front photo clarity enhancement fallback: ${t.message}")
            source
        }
    }

    fun isRunningOnEmulator(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        val hw = Build.HARDWARE.lowercase()
        val prod = Build.PRODUCT.lowercase()
        return fp.startsWith("generic") ||
            fp.contains("emulator") ||
            model.contains("sdk_gphone") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            hw.contains("ranchu") ||
            hw.contains("goldfish") ||
            prod.contains("sdk_gphone") ||
            prod.contains("emulator")
    }
}
