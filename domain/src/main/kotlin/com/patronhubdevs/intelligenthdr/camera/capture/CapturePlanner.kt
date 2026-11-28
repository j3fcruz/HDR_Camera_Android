package com.patronhubdevs.intelligenthdr.camera.capture

import com.patronhubdevs.intelligenthdr.camera.capabilities.BracketingMode
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraInfo
import com.patronhubdevs.intelligenthdr.camera.capabilities.DeviceFeatures
import com.patronhubdevs.intelligenthdr.settings.HdrSettings
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Last metered exposure from the live preview (what auto-exposure would use right now). */
data class Metering(val exposureTimeNs: Long, val iso: Int)

enum class PlanKind { MANUAL_SENSOR, AE_COMPENSATION, SINGLE_FRAME }

/** What the app will actually do for this camera right now. [shots] always has [baseIndex] pointing at the ~0 EV frame. */
data class CapturePlan(val kind: PlanKind, val shots: List<BracketShot>, val evIndices: List<Int>, val baseIndex: Int, val summary: String) {
    val frameCount: Int get() = shots.size
}

/**
 * Chooses the best HDR strategy this camera can really perform, from its reported characteristics only:
 *  1. manual sensor control (exact shutter/ISO per frame), 2. auto-exposure compensation (works on most cameras), 3. single-frame enhancement.
 * It never promises a bracket the hardware cannot deliver: a plan needs at least 1 EV of real exposure spread.
 */
object CapturePlanner {
    private const val NOMINAL_NS = 16_666_667L
    private const val NOMINAL_ISO = 100

    fun plan(info: CameraInfo?, features: DeviceFeatures?, settings: HdrSettings, metering: Metering?, maxFrames: Int = 7): CapturePlan {
        val s = settings.validated()
        val count = minOf(s.bracketCount, maxFrames).coerceIn(1, 7)
        fun single(reason: String): CapturePlan {
            val m = metering ?: Metering(NOMINAL_NS, NOMINAL_ISO)
            return CapturePlan(PlanKind.SINGLE_FRAME, listOf(BracketShot(m.exposureTimeNs, m.iso, 0f, 0f)), listOf(0), 0, "Single frame enhancement ($reason)")
        }
        if (info == null || features == null) return single("camera capabilities unavailable")
        if (count < 2) return single("bracket size 1 selected")

        val offsets = BracketPlanner.evOffsets(count, s.bracketStepEv)
        val candidates = ArrayList<CapturePlan>(2)

        // Strategy 1: exact shutter/ISO per frame (needs manual sensor control and a metered base exposure).
        if (features.bracketingMode == BracketingMode.MANUAL_SENSOR && metering != null && info.isoRange != null && info.exposureTimeRangeNs != null) {
            val limits = runCatching { SensorExposureLimits(info.exposureTimeRangeNs!!.start, info.exposureTimeRangeNs!!.endInclusive, info.isoRange!!.start, info.isoRange!!.endInclusive) }.getOrNull()
            if (limits != null) {
                val shots = BracketPlanner.plan(metering.exposureTimeNs, metering.iso, limits, offsets)
                val lo = shots.minOf { it.achievedEv }; val hi = shots.maxOf { it.achievedEv }
                if (hi - lo >= 1f) {
                    val clipped = shots.count { it.clipped }
                    candidates += CapturePlan(PlanKind.MANUAL_SENSOR, shots, emptyList(), shots.indices.minBy { abs(shots[it].requestedEv) },
                        "Manual-sensor bracket: $count frames, %.1f to %+.1f EV".format(lo, hi) + if (clipped > 0) " ($clipped limited by sensor range)" else "")
                }
            }
        }
        // Strategy 2: auto-exposure compensation (available on nearly every camera).
        val range = info.aeCompensationRange
        val step = info.aeCompensationStepEv
        if (range != null && step > 0.0) {
            val idx = offsets.map { (it / step).roundToInt().coerceIn(range.start, range.endInclusive) }.distinct().sorted()
            if (idx.size >= 2) {
                val evs = idx.map { (it * step).toFloat() }
                if (evs.max() - evs.min() >= 1f) {
                    val m = metering ?: Metering(NOMINAL_NS, NOMINAL_ISO)
                    val shots = evs.map { ev -> BracketShot((m.exposureTimeNs * 2.0.pow(ev.toDouble())).toLong().coerceAtLeast(1), m.iso, ev, ev) }
                    candidates += CapturePlan(PlanKind.AE_COMPENSATION, shots, idx, idx.indices.minBy { abs(idx[it]) },
                        "Exposure-compensation bracket: ${idx.size} frames, %+.1f to %+.1f EV".format(evs.min(), evs.max()))
                }
            }
        }
        // Choose by REAL exposure spread (what HDR needs); prefer exact manual control unless the alternative is clearly wider.
        fun spread(p: CapturePlan) = p.shots.maxOf { it.achievedEv } - p.shots.minOf { it.achievedEv }
        val manual = candidates.firstOrNull { it.kind == PlanKind.MANUAL_SENSOR }
        val ev = candidates.firstOrNull { it.kind == PlanKind.AE_COMPENSATION }
        if (manual != null && (ev == null || spread(manual) >= spread(ev) - 0.25f)) return manual
        if (ev != null) return ev
        return single("this camera cannot vary exposure by at least 1 EV")
    }
}
