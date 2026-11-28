package com.patronhubdevs.intelligenthdr.camera.capture

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Slider-position (0..1) <-> real camera value mapping for the Manual Controls screen. Shutter and ISO are logarithmic, like on a real camera. */
object ManualMapping {
    /** Longest shutter offered on the slider (sensors may support more, but hand-held HDR needs short exposures). */
    const val MAX_SHUTTER_NS = 1_000_000_000L

    private fun logLerp(lo: Double, hi: Double, pos: Float): Double = exp(ln(lo) + (ln(hi) - ln(lo)) * pos.coerceIn(0f, 1f))

    fun shutterNs(range: ClosedRange<Long>, pos: Float): Long {
        val lo = range.start.coerceAtLeast(1L).toDouble()
        val hi = min(range.endInclusive, MAX_SHUTTER_NS).toDouble().coerceAtLeast(lo)
        return logLerp(lo, hi, pos).roundToLong().coerceIn(range.start.coerceAtLeast(1L), range.endInclusive)
    }

    fun iso(range: ClosedRange<Int>, pos: Float): Int {
        val lo = range.start.coerceAtLeast(1).toDouble(); val hi = range.endInclusive.toDouble().coerceAtLeast(lo)
        return logLerp(lo, hi, pos).roundToInt().coerceIn(range.start.coerceAtLeast(1), range.endInclusive)
    }

    fun formatShutter(ns: Long): String =
        if (ns >= 500_000_000L) "%.1f s".format(ns / 1e9) else "1/%d s".format((1e9 / ns.coerceAtLeast(1)).roundToInt().coerceAtLeast(1))

    /** Focus slider: 0 = infinity, 1 = closest focus. Camera2 expresses focus distance in diopters (1/metres). */
    fun focusDiopters(minFocusDiopters: Float, pos: Float): Float = minFocusDiopters.coerceAtLeast(0f) * pos.coerceIn(0f, 1f)
    fun formatFocus(diopters: Float): String = if (diopters < 0.05f) "infinity" else "%.2f m".format(1f / diopters)
    fun evValue(index: Int, stepEv: Double): Float = (index * stepEv).toFloat()
    /** A saved exposure-compensation index may come from another camera; keep it inside this camera's range (0 when the camera has none). */
    fun clampEvIndex(index: Int, range: ClosedRange<Int>?): Int = if (range == null) 0 else index.coerceIn(range.start, maxOf(range.start, range.endInclusive))
}
