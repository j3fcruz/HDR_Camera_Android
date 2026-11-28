package com.patronhubdevs.intelligenthdr.camera.x

import com.patronhubdevs.intelligenthdr.camera.capture.BracketFrameSource
import com.patronhubdevs.intelligenthdr.camera.capture.BracketShot
import com.patronhubdevs.intelligenthdr.camera.capture.CaptureOutcome
import com.patronhubdevs.intelligenthdr.camera.capture.CapturePlan
import com.patronhubdevs.intelligenthdr.camera.capture.PlanKind
import android.graphics.Rect
import com.patronhubdevs.intelligenthdr.settings.CaptureGeometry
import java.nio.ByteBuffer

/**
 * Real-camera implementation of [BracketFrameSource]: sets the exposure for each frame, takes a JPEG, decodes it into the engine's float buffer.
 * The camera delivers [srcWidth]x[srcHeight] (upright); the frames given to the engine are [width]x[height], which is smaller only when the
 * memory budget lowered the resolution (the user is told). Each JPEG is decoded straight to that size, so a full-size copy never exists.
 */
class CameraXFrameSource(
    private val controller: CameraXController, private val plan: CapturePlan, private val width: Int, private val height: Int,
    private val geometry: CameraXController.FrameGeometry? = null, private val srcWidth: Int = width, private val srcHeight: Int = height,
) : BracketFrameSource {

    /** The JPEG of the ~0 EV frame (kept for EXIF metadata and for saving the untouched original). */
    @Volatile var baseJpeg: CapturedJpeg? = null; private set

    override fun capture(index: Int, shot: BracketShot, into: ByteBuffer): CaptureOutcome {
        try {
            when (plan.kind) {
                PlanKind.MANUAL_SENSOR -> { controller.setBracketExposure(shot.exposureTimeNs, shot.iso); Thread.sleep(MANUAL_SETTLE_MS) }
                PlanKind.AE_COMPENSATION -> { controller.setEvIndex(plan.evIndices[index]); Thread.sleep(EV_SETTLE_MS) }
                PlanKind.SINGLE_FRAME -> Unit
            }
            val jpeg = controller.takeJpeg()
            // Header-only check first: a frame of an unexpected size must not cost a full decode (or a buffer overrun).
            val raw = JpegFrames.rawSize(jpeg.bytes) ?: return CaptureOutcome.Failed("the camera returned an unreadable image")
            val rotated = jpeg.rotationDegrees % 180 != 0
            val g = geometry; val gc = g?.crop
            // 1) the JPEG is the full stream and CameraX's view-port crop still has to be applied; 2) otherwise trust the JPEG header and fit it.
            val cropRect: Rect? = if (g != null && gc != null && raw.first == g.fullWidth && raw.second == g.fullHeight &&
                (if (rotated) gc.height() to gc.width() else gc.width() to gc.height()) == (srcWidth to srcHeight)) gc
            else when (val fit = CaptureGeometry.fitFrame(raw.first, raw.second, rotated, srcWidth, srcHeight)) {
                CaptureGeometry.FrameFit.Exact -> null
                is CaptureGeometry.FrameFit.Crop -> Rect(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height)
                CaptureGeometry.FrameFit.Mismatch -> {
                    val up = if (rotated) raw.second to raw.first else raw
                    return CaptureOutcome.Failed("frame is ${up.first}x${up.second} but ${srcWidth}x${srcHeight} was expected")
                }
            }
            val bmp = JpegFrames.decodeUpright(jpeg.bytes, jpeg.rotationDegrees, width, height, cropRect) ?: return CaptureOutcome.Failed("the camera returned an unreadable image")
            try {
                if (bmp.width != width || bmp.height != height) return CaptureOutcome.Failed("decoded frame is ${bmp.width}x${bmp.height} but ${width}x${height} was expected")
                JpegFrames.toFloatRgb(bmp, into)
            } finally { bmp.recycle() }
            if (index == plan.baseIndex) baseJpeg = jpeg      // only the base frame's bytes are kept (EXIF + original); every other JPEG is garbage right here
            return CaptureOutcome.Ok
        } catch (t: Throwable) {
            return CaptureOutcome.Failed("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Always call after the bracket (success, failure or cancel) so the live preview returns to the user's exposure. */
    fun restoreExposure() {
        runCatching { controller.clearBracketExposure() }
        runCatching { controller.setEvIndex(controller.currentUserEvIndex) }
    }

    private companion object { const val MANUAL_SETTLE_MS = 180L; const val EV_SETTLE_MS = 250L }
}
