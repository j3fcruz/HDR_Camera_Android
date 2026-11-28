package com.patronhubdevs.intelligenthdr.settings

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Photo shape. [FULL] = exactly the shape of the camera screen (cropped, no black bars). [num]/[den] are written long side first. */
enum class CaptureRatio(val label: String, val num: Int, val den: Int) {
    R4_3("4:3", 4, 3), R16_9("16:9", 16, 9), R1_1("1:1", 1, 1), FULL("Full", 0, 0)
}

/** Pure geometry for the ratio feature (unit-tested on the JVM). View sizes are the laid-out camera view, in pixels, in its current orientation. */
object CaptureGeometry {
    /** True when the sensor stream should be the 16:9 family (less cropping for wide/tall shapes), false for the 4:3 family. */
    fun usesWideSensor(ratio: CaptureRatio, viewW: Int, viewH: Int): Boolean = when (ratio) {
        CaptureRatio.R16_9 -> true
        CaptureRatio.R4_3, CaptureRatio.R1_1 -> false
        CaptureRatio.FULL -> max(viewW, viewH).toDouble() / max(1, min(viewW, viewH)) >= 1.5
    }

    /** Crop rectangle shape (width, height) in the on-screen orientation: portrait views get a tall shape, landscape views a wide one. */
    fun viewport(ratio: CaptureRatio, viewW: Int, viewH: Int): Pair<Int, Int> {
        val w = max(1, viewW); val h = max(1, viewH)
        if (ratio == CaptureRatio.FULL) return w to h
        return if (h >= w) ratio.den to ratio.num else ratio.num to ratio.den
    }

    /** Pixel size (long side first, even numbers) with the aspect [aspectW]:[aspectH] and about [megapixels] million pixels: the memory budget stays the same whatever the shape. */
    fun targetSize(megapixels: Double, aspectW: Int, aspectH: Int): Pair<Int, Int> {
        val area = megapixels * 1_000_000.0
        val w = sqrt(area * aspectW / aspectH)
        val h = w * aspectH / aspectW
        fun even(v: Double) = max(2, (v / 2.0).roundToInt() * 2)
        return even(w) to even(h)
    }

    /**
     * Enforces the pixel cap on a camera's supported-size list while keeping its preference order: sizes above [maxPixels] are dropped.
     * If every size is above the cap (a sensor that only offers large JPEGs) the smallest one is returned, and the memory budget then
     * scales it down with a notice. CameraX's own CLOSEST_HIGHER fallback would otherwise pick e.g. 3840x2160 (8.3 MP) for a 6 MP request.
     */
    fun <T> capByPixels(sizes: List<T>, maxPixels: Long, pixels: (T) -> Long): List<T> {
        val ok = sizes.filter { pixels(it) <= maxPixels }
        return if (ok.isNotEmpty() || sizes.isEmpty()) ok else listOf(sizes.minBy(pixels))
    }

    /** How to turn a delivered JPEG into the frame the buffers were sized for. */
    sealed interface FrameFit {
        /** The JPEG already has the expected size. */
        data object Exact : FrameFit
        /** Take this centred rectangle of the JPEG's own (unrotated) pixels. */
        data class Crop(val left: Int, val top: Int, val width: Int, val height: Int) : FrameFit
        data object Mismatch : FrameFit
    }

    /**
     * Camera pipelines disagree on whether the JPEG is already cropped to the view port (a 1080x1920 JPEG was delivered where 1060x1920 was
     * announced). The JPEG header is the truth, so: equal size -> use as is; slightly larger in each side (within [tolerance]) -> centre-crop
     * the surplus (a view-port crop is centred); anything else -> [FrameFit.Mismatch]. Sizes: raw = stored JPEG size, expected = upright.
     */
    fun fitFrame(rawW: Int, rawH: Int, rotated: Boolean, expectedW: Int, expectedH: Int, tolerance: Double = 0.10): FrameFit {
        val ew = if (rotated) expectedH else expectedW; val eh = if (rotated) expectedW else expectedH
        if (rawW == ew && rawH == eh) return FrameFit.Exact
        if (rawW < ew || rawH < eh) return FrameFit.Mismatch
        if (rawW - ew > rawW * tolerance || rawH - eh > rawH * tolerance) return FrameFit.Mismatch
        return FrameFit.Crop((rawW - ew) / 2, (rawH - eh) / 2, ew, eh)
    }
}
