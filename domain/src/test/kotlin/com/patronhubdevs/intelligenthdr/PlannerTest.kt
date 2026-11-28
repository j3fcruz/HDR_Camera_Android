package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.camera.capabilities.*
import com.patronhubdevs.intelligenthdr.camera.capture.*
import com.patronhubdevs.intelligenthdr.settings.CaptureGeometry
import com.patronhubdevs.intelligenthdr.settings.CaptureRatio
import com.patronhubdevs.intelligenthdr.settings.*
import kotlin.math.abs

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }

private fun cam(
    level: HardwareLevel = HardwareLevel.FULL, caps: Set<Capability> = emptySet(),
    iso: ClosedRange<Int>? = 50..6400, exp: ClosedRange<Long>? = 100_000L..1_000_000_000L,
    comp: ClosedRange<Int>? = -12..12, step: Double = 1.0 / 6,
) = CameraInfo("0", Facing.BACK, level, caps, iso, exp, comp, step, 10f, 8f, true, listOf(PixelSize(4000, 3000)), emptyList(), setOf(0, 1), emptySet(), false, emptySet(), emptySet(), PixelSize(4000, 3000))

private val flagship = cam(caps = setOf(Capability.MANUAL_SENSOR, Capability.MANUAL_POST_PROCESSING))
private val midRange = cam(level = HardwareLevel.LIMITED, iso = null, exp = null)            // no manual sensor, +-2 EV via AE compensation
private val metered = Metering(16_666_667L, 100)                                               // 1/60 s, ISO 100

fun runPlannerTests(): Int {
    println("[capture planner]")
    run {
        val p = CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(), metered)
        println("  flagship: ${p.summary}")
        check(p.kind == PlanKind.MANUAL_SENSOR && p.frameCount == 3 && p.baseIndex == 1, "flagship gets a 3-frame manual bracket with the middle frame as base: $p")
        check(p.shots.map { it.achievedEv }.let { abs(it[0] + 2f) < 0.05f && abs(it[1]) < 0.05f && abs(it[2] - 2f) < 0.05f }, "achieved EVs are -2, 0, +2: ${p.shots.map { it.achievedEv }}")
        check(p.shots.zipWithNext().all { (a, b) -> a.exposureTimeNs.toDouble() * a.iso < b.exposureTimeNs.toDouble() * b.iso }, "frames ordered dark to bright")
    }
    run { // same camera, no metering yet -> still gets a real bracket through AE compensation
        val p = CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(), null)
        check(p.kind == PlanKind.AE_COMPENSATION && p.frameCount == 3 && p.evIndices == listOf(-12, 0, 12) && p.baseIndex == 1, "without metering, falls back to AE compensation: $p")
    }
    run {
        val p = CapturePlanner.plan(midRange, FeaturePolicy.decide(midRange), HdrSettings(), metered)
        println("  mid-range: ${p.summary}")
        check(p.kind == PlanKind.AE_COMPENSATION && p.evIndices == listOf(-12, 0, 12) && p.shots.map { it.achievedEv } == listOf(-2f, 0f, 2f), "mid-range phone (+-2 EV @1/6 step) brackets by AE compensation: $p")
        check(abs(p.shots[2].exposureTimeNs.toDouble() / p.shots[1].exposureTimeNs - 4.0) < 0.01, "nominal exposures are 2^EV apart (the engine only needs ratios)")
    }
    run { // narrow EV range is clamped, still >= 1 EV spread
        val c = cam(level = HardwareLevel.LEGACY, iso = null, exp = null, comp = -4..4, step = 0.5)  // +-2 EV
        val p = CapturePlanner.plan(c, FeaturePolicy.decide(c), HdrSettings(bracketCount = 5, bracketStepEv = 1f), null)
        check(p.kind == PlanKind.AE_COMPENSATION && p.frameCount == 5, "5-frame request on +-2 EV camera: $p")
        val c2 = cam(level = HardwareLevel.LEGACY, iso = null, exp = null, comp = -4..4, step = 0.5)
        val p2 = CapturePlanner.plan(c2, FeaturePolicy.decide(c2), HdrSettings(bracketCount = 3, bracketStepEv = 3f), null)
        check(p2.kind == PlanKind.AE_COMPENSATION && p2.frameCount == 3 && p2.shots.first().achievedEv == -2f && p2.shots.last().achievedEv == 2f, "requested +-3 EV is clamped to the hardware's +-2 EV: ${p2.shots.map { it.achievedEv }}")
    }
    run { // a camera with almost no exposure range cannot do HDR: it must say so instead of faking a bracket
        val c = cam(level = HardwareLevel.LEGACY, iso = null, exp = null, comp = -1..1, step = 0.25)
        val p = CapturePlanner.plan(c, FeaturePolicy.decide(c), HdrSettings(), metered)
        println("  tiny range: ${p.summary}")
        check(p.kind == PlanKind.SINGLE_FRAME && p.frameCount == 1 && p.shots[0].exposureTimeNs == metered.exposureTimeNs, "falls back to single-frame enhancement using the metered exposure: $p")
    }
    run { // manual sensor reported but the sensor range is too tight to bracket -> falls back to EV compensation
        val c = cam(caps = setOf(Capability.MANUAL_SENSOR), iso = 100..100, exp = 10_000_000L..20_000_000L)
        val p = CapturePlanner.plan(c, FeaturePolicy.decide(c), HdrSettings(), metered)
        check(p.kind == PlanKind.AE_COMPENSATION, "tight manual range falls back to AE compensation: $p")
    }
    run {
        check(CapturePlanner.plan(null, null, HdrSettings(), metered).kind == PlanKind.SINGLE_FRAME, "unknown capabilities -> single frame")
        check(CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(bracketCount = 1), metered).kind == PlanKind.SINGLE_FRAME, "bracket size 1 -> single frame")
        val seven = CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(bracketCount = 7), metered, maxFrames = 7)
        val capped = CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(bracketCount = 7), metered, maxFrames = 3)
        check(seven.frameCount == 7 && capped.frameCount == 3, "low-memory devices cap the frame count (7 -> ${seven.frameCount}, capped ${capped.frameCount})")
        val bad = CapturePlanner.plan(flagship, FeaturePolicy.decide(flagship), HdrSettings(bracketCount = 99, bracketStepEv = -4f), metered)
        check(bad.frameCount in 1..7, "out-of-range settings are clamped, never reach the engine: ${bad.frameCount}")
    }
    println("[settings + device budget]")
    run {
        val v = HdrSettings(bracketCount = 50, bracketStepEv = 99f, jpegQuality = 5, denoiseStrength = -1f, sharpenAmount = 9f, toneDetail = 0f, shadowLift = 5f, highlightCompress = -2f, saturation = 7f, noiseA = 9f, noiseB = 0f).validated()
        check(v.bracketCount == 7 && v.bracketStepEv == 3f && v.jpegQuality == 60 && v.denoiseStrength == 0f && v.sharpenAmount == 2f && v.toneDetail == 0.5f && v.shadowLift == 1f && v.highlightCompress == 0f && v.saturation == 1.5f && v.noiseA == 0.05f && v.noiseB > 0f, "validated() clamps every field: $v")
        check(HdrSettings().validated() == HdrSettings(), "defaults are already valid")
        check(!HdrSettings().includeLocation && HdrSettings().saveOriginal, "GPS is opt-in; originals are kept by default")
        check(DeviceBudget.defaultResolution(2_000, false) == ResolutionPreset.FAST && DeviceBudget.defaultResolution(8_000, true) == ResolutionPreset.FAST && DeviceBudget.defaultResolution(8_000, false) == ResolutionPreset.BALANCED, "default resolution follows RAM")
        check(DeviceBudget.maxFrames(1_500, false) == 3 && DeviceBudget.maxFrames(3_000, false) == 5 && DeviceBudget.maxFrames(8_000, false) == 7 && DeviceBudget.maxFrames(8_000, true) == 3, "frame cap follows RAM / low-RAM flag")
        check(DeviceBudget.nativeBytes(ResolutionPreset.BALANCED, 3) == 5L * 2048 * 1536 * 12, "native memory model")
        check(DeviceBudget.fit(ResolutionPreset.HIGH, 3, 700) == ResolutionPreset.BALANCED, "HIGH does not fit in 700 MB, BALANCED does: ${DeviceBudget.fit(ResolutionPreset.HIGH, 3, 700)}")
        check(DeviceBudget.fitsPixels(2048, 1536, 3, 600) && !DeviceBudget.fitsPixels(4000, 3000, 7, 600), "fitsPixels uses actual dimensions")
        check(DeviceBudget.fit(ResolutionPreset.HIGH, 3, 4_000) == ResolutionPreset.HIGH && DeviceBudget.fit(ResolutionPreset.FAST, 7, 50) == null, "fit keeps the wanted preset when it fits, null when nothing does")
    }
    println("[capture geometry]")
    run {
        val (w43, h43) = CaptureGeometry.targetSize(3.1, 4, 3); val (w169, h169) = CaptureGeometry.targetSize(3.1, 16, 9)
        check(w43 % 2 == 0 && h43 % 2 == 0 && abs(w43 * h43 / 1e6 - 3.1) < 0.05 && abs(w43.toDouble() / h43 - 4.0 / 3) < 0.01, "4:3 target keeps ~3.1 MP: ${w43}x$h43")
        check(abs(w169 * h169 / 1e6 - 3.1) < 0.05 && abs(w169.toDouble() / h169 - 16.0 / 9) < 0.01, "16:9 target keeps the same ~3.1 MP budget: ${w169}x$h169")
        check(CaptureGeometry.viewport(CaptureRatio.R4_3, 1080, 2000) == 3 to 4 && CaptureGeometry.viewport(CaptureRatio.R4_3, 2000, 1080) == 4 to 3, "viewport is tall in portrait, wide in landscape")
        check(CaptureGeometry.viewport(CaptureRatio.R16_9, 1080, 2000) == 9 to 16 && CaptureGeometry.viewport(CaptureRatio.R1_1, 1080, 2000) == 1 to 1, "16:9 portrait = 9:16, 1:1 stays square")
        check(CaptureGeometry.viewport(CaptureRatio.FULL, 1080, 2200) == 1080 to 2200 && CaptureGeometry.viewport(CaptureRatio.FULL, 0, 0) == 1 to 1, "Full follows the view, never zero")
        check(CaptureGeometry.usesWideSensor(CaptureRatio.R16_9, 1, 1) && !CaptureGeometry.usesWideSensor(CaptureRatio.R4_3, 1080, 2400) && !CaptureGeometry.usesWideSensor(CaptureRatio.R1_1, 1080, 2400), "sensor family for fixed ratios")
        check(CaptureGeometry.usesWideSensor(CaptureRatio.FULL, 1080, 2200) && !CaptureGeometry.usesWideSensor(CaptureRatio.FULL, 1080, 1440), "Full uses 16:9 sensor only for tall/wide screens (20:9 yes, 4:3 no)")
        check(HdrSettings().ratio == CaptureRatio.R4_3 && HdrSettings().validated().ratio == CaptureRatio.R4_3, "default shape is the full-sensor 4:3")
    }
    println("[manual mapping]")
    run {
        val exp = 100_000L..2_000_000_000L; val iso = 50..6400
        check(ManualMapping.shutterNs(exp, 0f) == 100_000L, "shutter pos 0 = fastest")
        check(ManualMapping.shutterNs(exp, 1f) == ManualMapping.MAX_SHUTTER_NS, "shutter pos 1 is capped at 1 s even when the sensor allows 2 s")
        val mid = ManualMapping.shutterNs(100_000L..1_000_000_000L, 0.5f)
        check(abs(mid - 10_000_000L) < 50_000L, "log scale: halfway between 1/10000 s and 1 s is ~1/100 s (got $mid)")
        check((0..20).map { ManualMapping.shutterNs(exp, it / 20f) }.zipWithNext().all { (a, b) -> a <= b }, "shutter slider is monotonic")
        check(ManualMapping.iso(iso, 0f) == 50 && ManualMapping.iso(iso, 1f) == 6400 && abs(ManualMapping.iso(iso, 0.5f) - 566) <= 2, "ISO endpoints and geometric midpoint (566): ${ManualMapping.iso(iso, 0.5f)}")
        check(ManualMapping.iso(100..100, 0.7f) == 100 && ManualMapping.shutterNs(5_000_000L..5_000_000L, 0.3f) == 5_000_000L, "degenerate ranges stay valid")
        check(ManualMapping.shutterNs(exp, -3f) == 100_000L && ManualMapping.shutterNs(exp, 9f) == ManualMapping.MAX_SHUTTER_NS, "out-of-range slider positions are clamped")
        check(ManualMapping.formatShutter(16_666_667L) == "1/60 s" && ManualMapping.formatShutter(1_000_000_000L) == "1.0 s" && ManualMapping.formatShutter(500_000_000L) == "0.5 s" && ManualMapping.formatShutter(1L) == "1/1000000000 s", "shutter formatting: ${ManualMapping.formatShutter(16_666_667L)}")
        check(ManualMapping.clampEvIndex(20, -12..12) == 12 && ManualMapping.clampEvIndex(-20, -12..12) == -12 && ManualMapping.clampEvIndex(3, -12..12) == 3 && ManualMapping.clampEvIndex(5, null) == 0, "saved EV index is clamped to this camera's range (0 without one)")
        check(ManualMapping.focusDiopters(10f, 0f) == 0f && ManualMapping.focusDiopters(10f, 1f) == 10f && ManualMapping.focusDiopters(-5f, 1f) == 0f, "focus mapping and negative guard")
        check(ManualMapping.formatFocus(0f) == "infinity" && ManualMapping.formatFocus(10f) == "0.10 m" && ManualMapping.formatFocus(2f) == "0.50 m", "focus formatting")
        check(abs(ManualMapping.evValue(-12, 1.0 / 6) + 2f) < 1e-4f, "EV index to EV: -12 * 1/6 = -2")
    }
    println("[manual option planner]")
    run {
        val auto = ManualOptionState(null, null, null)
        // The regression: binding the camera with no manual settings must NOT send a clear (it blocked the main thread on a real phone).
        check(ManualOptionPlanner.decide(auto, appliedBefore = false) == OptionAction.None, "all-automatic + nothing applied -> send nothing")
        check(ManualOptionPlanner.decide(auto, appliedBefore = true) == OptionAction.Clear, "all-automatic after options were applied -> clear them")
        val exp = ManualOptionState(16_666_667L to 100, null, null)
        check(ManualOptionPlanner.decide(exp, false) == OptionAction.Set(exp) && ManualOptionPlanner.decide(exp, true) == OptionAction.Set(exp), "manual exposure -> set")
        val focus = ManualOptionState(null, 2.5f, null); val awb = ManualOptionState(null, null, 5)
        check(ManualOptionPlanner.decide(focus, false) is OptionAction.Set && ManualOptionPlanner.decide(awb, false) is OptionAction.Set, "focus-only and white-balance-only states are also sent")
        check(auto.isAutomatic && !exp.isAutomatic && !focus.isAutomatic && !awb.isAutomatic, "isAutomatic")
        // a full lifecycle: bind (nothing), user sets exposure (set), user resets (clear once), further resets are no-ops
        var applied = false; val actions = ArrayList<OptionAction>()
        fun step(st: ManualOptionState) { val a = ManualOptionPlanner.decide(st, applied); actions += a; applied = when (a) { is OptionAction.Set -> true; OptionAction.Clear -> false; OptionAction.None -> applied } }
        step(auto); step(exp); step(auto); step(auto)
        check(actions == listOf(OptionAction.None, OptionAction.Set(exp), OptionAction.Clear, OptionAction.None), "bind -> set -> reset -> reset again is None, Set, Clear, None: $actions")
        check(ManualOptionPlanner.effectiveExposure(100L to 50, 200L to 100) == (200L to 100), "a bracket frame's exposure overrides the user's")
        check(ManualOptionPlanner.effectiveExposure(100L to 50, null) == (100L to 50) && ManualOptionPlanner.effectiveExposure(null, null) == null, "no bracket -> user's exposure; neither -> null")
    }
    println("[capture planner] $checks checks, $failures failed")
    return failures
}
