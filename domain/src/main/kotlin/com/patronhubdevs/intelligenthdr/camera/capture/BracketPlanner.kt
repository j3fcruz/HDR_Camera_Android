package com.patronhubdevs.intelligenthdr.camera.capture

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class SensorExposureLimits(val minExposureNs: Long, val maxExposureNs: Long, val minIso: Int, val maxIso: Int) {
    init { require(minExposureNs > 0 && maxExposureNs >= minExposureNs && minIso > 0 && maxIso >= minIso) { "invalid sensor limits" } }
}

/** One manual shot. [achievedEv] differs from [requestedEv] when the sensor limits clip the request. */
data class BracketShot(val exposureTimeNs: Long, val iso: Int, val requestedEv: Float, val achievedEv: Float) {
    val clipped: Boolean get() = abs(requestedEv - achievedEv) > 0.1f
}

/** Computes manual Camera2 exposure settings for an HDR bracket from the metered base exposure and real sensor limits. */
object BracketPlanner {
    /** Symmetric EV offsets about 0 (mirrors the native phcie::plan_bracket_ev): n=3,step=2 -> -2,0,+2. */
    fun evOffsets(count: Int, stepEv: Float): List<Float> {
        require(count in 1..15 && stepEv > 0f) { "count 1..15 and positive step required" }
        return List(count) { (it - (count - 1) * 0.5f) * stepEv }
    }

    /**
     * Prefers the shutter (no noise cost) up to [maxHandheldNs], then raises/lowers ISO within the sensor range.
     * Never returns values outside [limits]; reports clipping honestly through [BracketShot.achievedEv].
     */
    fun plan(baseExposureNs: Long, baseIso: Int, limits: SensorExposureLimits, offsets: List<Float>, maxHandheldNs: Long = 66_666_667L): List<BracketShot> {
        require(baseExposureNs > 0 && baseIso > 0) { "base exposure must be positive" }
        val capNs = minOf(limits.maxExposureNs, maxOf(maxHandheldNs, limits.minExposureNs))
        val baseLight = baseExposureNs.toDouble() * baseIso
        return offsets.map { ev ->
            val target = baseLight * 2.0.pow(ev.toDouble())
            // 1) keep ISO, move the shutter inside [min, cap]
            var timeNs = (target / baseIso).coerceIn(limits.minExposureNs.toDouble(), capNs.toDouble())
            // 2) make up the remainder with ISO inside the sensor range
            var iso = (target / timeNs).coerceIn(limits.minIso.toDouble(), limits.maxIso.toDouble())
            // 3) if ISO hit its floor while the shutter is still above minimum, the image is brighter than asked: shorten the shutter
            if (iso * timeNs > target * 1.0001 && iso <= limits.minIso + 1e-9) {
                timeNs = (target / iso).coerceIn(limits.minExposureNs.toDouble(), capNs.toDouble())
            }
            val t = timeNs.roundToLong().coerceIn(limits.minExposureNs, limits.maxExposureNs)
            val isoI = iso.roundToInt().coerceIn(limits.minIso, limits.maxIso)
            val achieved = (ln(t.toDouble() * isoI / baseLight) / ln(2.0)).toFloat()
            BracketShot(t, isoI, ev, achieved)
        }
    }
}
