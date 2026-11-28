package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.camera.capabilities.*
import com.patronhubdevs.intelligenthdr.camera.capture.*
import com.patronhubdevs.intelligenthdr.settings.StoragePolicy
import kotlin.math.abs

private var failures = 0
private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }
private fun near(a: Float, b: Float, tol: Float = 0.01f) = abs(a - b) <= tol

private fun info(
    level: HardwareLevel = HardwareLevel.FULL, caps: Set<Capability> = emptySet(),
    iso: ClosedRange<Int>? = 50..6400, exp: ClosedRange<Long>? = 100_000L..1_000_000_000L,
    comp: ClosedRange<Int>? = -12..12, step: Double = 1.0 / 6, focus: Float = 10f, awb: Set<Int> = setOf(0, 1),
    raw: List<PixelSize> = emptyList(), profiles: Set<Long> = emptySet(), flash: Boolean = true,
) = CameraInfo("0", Facing.BACK, level, caps, iso, exp, comp, step, focus, 8f, flash,
    listOf(PixelSize(4000, 3000), PixelSize(8000, 6000), PixelSize(1920, 1080)), raw, awb, emptySet(), false, emptySet(), profiles, PixelSize(8000, 6000))

fun runPureLogicTests(): Int {
    println("[bracket planner]")
    check(BracketPlanner.evOffsets(3, 2f) == listOf(-2f, 0f, 2f), "evOffsets(3,2)")
    check(BracketPlanner.evOffsets(4, 1f) == listOf(-1.5f, -0.5f, 0.5f, 1.5f), "evOffsets(4,1)")
    check(runCatching { BracketPlanner.evOffsets(0, 1f) }.isFailure && runCatching { BracketPlanner.evOffsets(3, 0f) }.isFailure, "invalid offsets rejected")
    val lim = SensorExposureLimits(100_000L, 500_000_000L, 50, 3200)
    val base = 16_666_667L // 1/60 s
    val shots = BracketPlanner.plan(base, 100, lim, listOf(0f, 2f, 4f, -2f, -4f, 8f, -9f))
    shots.forEach { println("  ev %+.1f -> %.3f ms ISO %d achieved %+.2f%s".format(it.requestedEv, it.exposureTimeNs / 1e6, it.iso, it.achievedEv, if (it.clipped) " CLIPPED" else "")) }
    fun s(ev: Float) = shots.first { it.requestedEv == ev }
    check(near(s(0f).achievedEv, 0f) && s(0f).iso == 100, "ev 0 is the base exposure")
    check(near(s(2f).achievedEv, 2f) && s(2f).iso == 100 && abs(s(2f).exposureTimeNs - 66_666_668L) < 5, "+2 EV uses shutter only (1/15 s)")
    check(near(s(4f).achievedEv, 4f) && s(4f).iso == 400 && abs(s(4f).exposureTimeNs - 66_666_667L) < 5, "+4 EV hits handheld cap then raises ISO to 400")
    check(near(s(-2f).achievedEv, -2f) && s(-2f).iso == 100, "-2 EV shortens shutter")
    check(near(s(-4f).achievedEv, -4f) && s(-4f).iso == 100, "-4 EV")
    check(s(8f).clipped && s(8f).iso == 3200 && near(s(8f).achievedEv, 7f, 0.05f), "+8 EV clipped by max ISO, reported honestly (achieved ~+7)")
    check(s(-9f).clipped && s(-9f).exposureTimeNs == 100_000L && s(-9f).iso == 50, "-9 EV clipped at both sensor floors")
    check(shots.all { it.exposureTimeNs in lim.minExposureNs..lim.maxExposureNs && it.iso in lim.minIso..lim.maxIso }, "never outside sensor limits")
    check(shots.filter { !it.clipped }.map { it.requestedEv }.zipWithNext().isNotEmpty(), "unclipped shots exist")
    val order = BracketPlanner.plan(base, 100, lim, BracketPlanner.evOffsets(7, 1f))
    check(order.zipWithNext().all { (a, b) -> a.exposureTimeNs.toDouble() * a.iso <= b.exposureTimeNs.toDouble() * b.iso * 1.0001 }, "total exposure non-decreasing with EV")
    val slow = BracketPlanner.plan(100_000_000L, 100, lim, listOf(0f)) // metered 1/10 s, handheld cap is 1/15 s
    check(near(slow[0].achievedEv, 0f) && slow[0].exposureTimeNs <= 66_666_667L + 1 && slow[0].iso > 100, "slow base exposure: cap shutter, compensate with ISO")
    check(runCatching { BracketPlanner.plan(0L, 100, lim, listOf(0f)) }.isFailure && runCatching { SensorExposureLimits(0, 1, 1, 1) }.isFailure, "invalid inputs rejected")

    println("[feature policy]")
    val flagship = FeaturePolicy.decide(info(caps = setOf(Capability.MANUAL_SENSOR, Capability.MANUAL_POST_PROCESSING, Capability.RAW, Capability.BURST_CAPTURE, Capability.DYNAMIC_RANGE_TEN_BIT),
        raw = listOf(PixelSize(8000, 6000)), profiles = setOf(1L, 2L, 4L)))
    check(flagship.manualExposure && flagship.manualFocus && flagship.rawCapture && flagship.burstCapture && flagship.manualWhiteBalance && flagship.tenBitHdrVideo, "flagship: everything offered")
    check(flagship.bracketingMode == BracketingMode.MANUAL_SENSOR && flagship.maxJpeg == PixelSize(8000, 6000), "flagship: manual bracketing, largest JPEG")
    // Typical mid-range device: LIMITED, no MANUAL_SENSOR, AE compensation -12..12 in 1/6 EV steps (exactly +-2 EV).
    val mid = FeaturePolicy.decide(info(level = HardwareLevel.LIMITED, caps = setOf(Capability.BURST_CAPTURE), iso = null, exp = null, comp = -12..12, step = 1.0 / 6, focus = 0f, awb = setOf(1)))
    check(mid.bracketingMode == BracketingMode.AE_COMPENSATION && mid.evCompensationBracketing && !mid.manualExposure && !mid.rawCapture && !mid.manualFocus, "mid-range: falls back to AE-compensation bracketing (+-2 EV @ 1/6 step)")
    check(near(mid.maxEvCompensation.toFloat(), 2f, 1e-4f), "max EV compensation 2.0 (${mid.maxEvCompensation})")
    // LEGACY level: reported MANUAL_SENSOR is not trusted. +-2 EV (-4..4 @ 0.5) is exactly enough for AE-compensation bracketing...
    val legacy = FeaturePolicy.decide(info(level = HardwareLevel.LEGACY, caps = setOf(Capability.MANUAL_SENSOR), comp = -4..4, step = 0.5))
    check(!legacy.manualExposure && legacy.bracketingMode == BracketingMode.AE_COMPENSATION, "LEGACY level: manual exposure not trusted, +-2 EV still allows AE-compensation bracketing")
    // ...while +-1 EV (-2..2 @ 0.5) is too small to bracket at all.
    val tiny = FeaturePolicy.decide(info(level = HardwareLevel.LEGACY, caps = setOf(Capability.MANUAL_SENSOR), comp = -2..2, step = 0.5))
    check(!tiny.manualExposure && tiny.bracketingMode == BracketingMode.NONE && !tiny.evCompensationBracketing, "+-1 EV span is too small: no HDR bracketing offered")
    check(!FeaturePolicy.decide(info(caps = setOf(Capability.RAW), raw = emptyList())).rawCapture, "RAW capability without RAW sizes is not offered")
    check(!FeaturePolicy.decide(info(caps = setOf(Capability.MANUAL_SENSOR), iso = null)).manualExposure, "manual exposure needs reported ISO range")
    check(!FeaturePolicy.decide(info(caps = setOf(Capability.DYNAMIC_RANGE_TEN_BIT), profiles = setOf(1L))).tenBitHdrVideo, "10-bit capability with only the standard profile is not HDR video")
    check(!FeaturePolicy.decide(info(flash = false)).flash, "flash follows characteristics")
    check(FeaturePolicy.decide(info(comp = null)).bracketingMode == BracketingMode.NONE, "no AE compensation range -> no EV bracketing")

    println("[storage policy]")
    check(StoragePolicy.needsLegacyStoragePermission(26) && StoragePolicy.needsLegacyStoragePermission(28), "API 26-28 need the legacy storage permission")
    check(!StoragePolicy.needsLegacyStoragePermission(29) && !StoragePolicy.needsLegacyStoragePermission(33) && !StoragePolicy.needsLegacyStoragePermission(36), "API 29+ (scoped storage) needs none")
    check(StoragePolicy.mustRequest(28, writeGranted = false, readGranted = false), "API 28 without grants must request")
    check(StoragePolicy.mustRequest(26, writeGranted = true, readGranted = false), "API 26 with only write granted must still request (Gallery needs read)")
    check(!StoragePolicy.mustRequest(27, writeGranted = true, readGranted = true), "API 27 with both granted does not request")
    check(!StoragePolicy.mustRequest(33, writeGranted = false, readGranted = false), "API 33 never requests, whatever is granted")

    println("[pure-logic JVM tests] $checks checks, $failures failed")
    return failures
}
