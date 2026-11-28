package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.settings.*
import kotlin.math.abs

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }
private const val MB = 1_048_576L
private fun snap(totalMb: Long, availMb: Long, heapMaxMb: Long = 256, heapUsedMb: Long = 60, low: Boolean = false) =
    MemorySnapshot(heapMaxMb * MB, heapUsedMb * MB, availMb * MB, totalMb * MB, low)

fun runMemoryBudgetTests(): Int {
    failures = 0; checks = 0
    println("[hdr memory budget]")

    // --- the field crash, reproduced on paper: 4K float RGB frame + ART array overhead (12 B header + 7 B alignment pad) = 99,532,819
    val e4k = HdrMemoryBudget.estimate(3840, 2160, 5)
    check(e4k.frameBufferBytes == 99_532_800L && e4k.frameBufferBytes + 19 == 99_532_819L, "root cause: one 3840x2160 float frame is 99,532,800 B (+19 = the 99,532,819 B allocation that failed)")
    check(7 * e4k.frameBufferBytes > 256 * MB * 2, "5 brackets + output + render buffer at 4K need ${7 * e4k.frameBufferBytes / MB} MB: far above the 256 MB Java heap, so Java-heap-backed buffers could never work")

    val mid = snap(6000, 2500)
    // --- regression matrix: 3/5 frames at 2 MP and 6 MP fit unchanged on a normal device
    for ((frames, w, h, label) in listOf(Q(3, 1600, 1200, "3 frames @2MP"), Q(5, 1600, 1200, "5 frames @2MP"), Q(3, 2880, 2160, "3 frames @6MP"), Q(5, 2880, 2160, "5 frames @6MP"))) {
        val d = HdrMemoryBudget.decide(w, h, frames, mid)
        check(d is BudgetDecision.Proceed && d.width == w && d.height == h && d.frames == frames && d.notice == null, "$label proceeds unchanged, no notice")
        if (d is BudgetDecision.Proceed) check(HdrMemoryBudget.fits(d.estimate, mid), "$label estimate fits the budget (${d.estimate.peakNativeBytes / MB} MB native, ${d.estimate.javaTransientBytes / MB} MB java)")
    }
    // --- the 6 MP maximum applies to every aspect ratio, including a camera that offers more
    val shapes = listOf(
        "4:3" to CaptureGeometry.targetSize(ResolutionPreset.HIGH.megapixels, 4, 3), "16:9" to CaptureGeometry.targetSize(ResolutionPreset.HIGH.megapixels, 16, 9),
        "1:1" to CaptureGeometry.targetSize(ResolutionPreset.HIGH.megapixels, 1, 1), "Full (tall phone, 16:9 sensor)" to CaptureGeometry.targetSize(ResolutionPreset.HIGH.megapixels, 16, 9),
        "Full (4:3 sensor)" to CaptureGeometry.targetSize(ResolutionPreset.HIGH.megapixels, 4, 3),
    )
    for ((name, wh) in shapes) {
        val d = HdrMemoryBudget.decide(wh.first, wh.second, 5, mid)
        check(d is BudgetDecision.Proceed && d.width.toLong() * d.height <= HdrMemoryBudget.MAX_PIXELS, "$name target ${wh.first}x${wh.second} stays within 6 MP")
    }
    // the exact crash input: a 3840x2160 (8.3 MP) JPEG on the 16:9 path is cut to the 6 MP cap with a notice, same aspect
    val d4k = HdrMemoryBudget.decide(3840, 2160, 5, mid) as BudgetDecision.Proceed
    check(d4k.width.toLong() * d4k.height <= HdrMemoryBudget.MAX_PIXELS && d4k.width % 2 == 0 && d4k.height % 2 == 0, "4K frame is limited to <= 6 MP with even sides: ${d4k.width}x${d4k.height}")
    check(abs(d4k.width.toDouble() / d4k.height - 3840.0 / 2160.0) < 0.01, "aspect ratio preserved when limiting")
    check(d4k.notice != null && "6 MP" in d4k.notice!! && d4k.frames == 5, "user is told about the cap; bracket count untouched: ${d4k.notice}")

    // --- insufficient memory: lower resolution first, then fewer frames (always with a notice), else a clear refusal
    val low = snap(3000, 600, low = false)
    val dl = HdrMemoryBudget.decide(2880, 2160, 5, low)
    check(dl is BudgetDecision.Proceed && dl.frames == 5 && dl.width.toLong() * dl.height in HdrMemoryBudget.MIN_PIXELS until HdrMemoryBudget.MAX_PIXELS && dl.notice?.contains("memory is low") == true,
        "low memory: 5 frames kept, resolution lowered with a notice (${(dl as? BudgetDecision.Proceed)?.let { "${it.width}x${it.height}" }})")
    check(dl is BudgetDecision.Proceed && HdrMemoryBudget.fits(dl.estimate, low), "downgraded configuration fits the budget")
    val tight = snap(2500, 460)   // 5 frames (1.4 MP) and 4 frames (1.7 MP) cannot reach the 1.92 MP floor, 3 frames (2.1 MP) can
    val dt = HdrMemoryBudget.decide(1600, 1200, 5, tight)
    check(dt is BudgetDecision.Proceed && dt.frames < 5 && dt.notice?.contains("frames") == true, "tighter memory: bracket reduced AND the user is told (${(dt as? BudgetDecision.Proceed)?.frames} frames)")
    val none = snap(1800, 300)
    val dr = HdrMemoryBudget.decide(2880, 2160, 5, none)
    check(dr is BudgetDecision.Reject && "Not enough free memory" in dr.reason && "5 frames" in dr.reason, "no safe configuration: refused with a readable reason, no crash")
    val dr3 = HdrMemoryBudget.decide(1600, 1200, 3, snap(1800, 300))
    check(dr3 is BudgetDecision.Reject, "a 3-frame request is never reduced below 3 frames; it is refused instead")
    val d1 = HdrMemoryBudget.decide(1600, 1200, 1, snap(1800, 450))
    check(d1 is BudgetDecision.Proceed && d1.frames == 1, "a single-frame request stays single")

    // --- Java heap pressure alone also lowers the plan (heap 250 of 256 MB in use)
    val heapFull = snap(8000, 4000, heapUsedMb = 250)
    val dh = HdrMemoryBudget.decide(2880, 2160, 3, heapFull)
    check(dh is BudgetDecision.Reject || (dh is BudgetDecision.Proceed && dh.width.toLong() * dh.height < 2880L * 2160 && HdrMemoryBudget.fits(dh.estimate, heapFull)), "a nearly full Java heap cannot be planned past")

    // --- properties over a grid: never exceeds the cap or the budget, even sides, aspect kept, monotonic in available memory
    var bad = 0; var lastPx = -1L
    for (avail in listOf(300L, 400L, 500L, 700L, 1000L, 1500L, 2500L, 5000L)) {
        for (total in listOf(2000L, 4000L, 8000L)) for (frames in listOf(1, 3, 5, 7)) for ((w, h) in listOf(1600 to 1200, 2880 to 2160, 3840 to 2160, 4000 to 3000, 3326 to 1870, 2494 to 2494)) {
            val m = snap(total, minOf(avail, total))
            val d = HdrMemoryBudget.decide(w, h, frames, m)
            if (d is BudgetDecision.Proceed) {
                val px = d.width.toLong() * d.height
                val ok = px <= HdrMemoryBudget.MAX_PIXELS && d.width % 2 == 0 && d.height % 2 == 0 && d.frames in minOf(frames, 3)..frames &&
                    HdrMemoryBudget.fits(d.estimate, m) && abs(d.width.toDouble() / d.height - w.toDouble() / h) < 0.02 && (d.frames != frames || d.width != w || d.height != h || d.notice == null || w.toLong() * h > HdrMemoryBudget.MAX_PIXELS)
                if (!ok) { bad++; println("  violation: ${w}x$h f=$frames avail=$avail total=$total -> ${d.width}x${d.height} f=${d.frames}") }
            }
        }
    }
    check(bad == 0, "grid of 576 device/size/bracket combinations: every Proceed fits the budget, cap, evenness, aspect and notice rules")
    for (avail in listOf(500L, 800L, 1200L, 2000L, 4000L)) { val d = HdrMemoryBudget.maxPixelsFor(5, snap(8000, avail)); check(d >= lastPx, "more free memory never lowers the allowed pixels ($avail MB -> $d)"); lastPx = d }
    check(HdrMemoryBudget.scaleTo(3840, 2160, HdrMemoryBudget.MAX_PIXELS).let { it.first.toLong() * it.second <= HdrMemoryBudget.MAX_PIXELS }, "scaleTo respects the pixel limit exactly")
    check(HdrMemoryBudget.scaleTo(1601, 1201, 10_000_000) == 1600 to 1200 || HdrMemoryBudget.scaleTo(1601, 1201, 10_000_000).let { it.first % 2 == 0 && it.second % 2 == 0 }, "odd sizes are rounded to even")

    // --- diagnostics tracker: peaks, retained frames, duration, no image data in the summary
    var t = 1_000L; var heap = 40L * MB; var frames = 0
    val tracker = JobMemoryTracker({ MemorySample(heap, 256 * MB, 90 * MB, frames * 70 * MB, frames, 1) }, { t }, HdrMemoryBudget.estimate(2880, 2160, 5))
    for (step in 1..6) { frames = step; heap += 3 * MB; t += 100; tracker.sample() }
    frames = 0; heap = 50L * MB; t += 400; tracker.sample()
    check(tracker.peakRetainedFrames == 6 && tracker.peakJavaHeapUsed == 58 * MB && tracker.peakFrameBuffers == 6 * 70 * MB, "tracker keeps peaks, not last values")
    check(tracker.last.retainedFrames == 0 && tracker.durationMs == 1000L, "tracker reports the final state and the elapsed time")
    check(tracker.summary().let { "2880x2160x5f" in it && "retainedFrames=6" in it && "time=1000ms" in it }, "summary line has size, peaks and duration: ${tracker.summary()}")

    // --- reported failure: "frame is 1080x1920 but 1060x1920 was expected"
    run {
        val f = CaptureGeometry.fitFrame(1080, 1920, false, 1060, 1920)
        check(f == CaptureGeometry.FrameFit.Crop(10, 0, 1060, 1920), "1080x1920 JPEG for a 1060x1920 buffer: centre-crop 10 px each side, no failure ($f)")
        check(CaptureGeometry.fitFrame(1920, 1080, true, 1060, 1920) == CaptureGeometry.FrameFit.Crop(0, 10, 1920, 1060), "same frame delivered rotated (raw 1920x1080, rotation 90): crop applied on the raw top/bottom")
        check(CaptureGeometry.fitFrame(1060, 1920, false, 1060, 1920) == CaptureGeometry.FrameFit.Exact, "already-cropped JPEG is used as is")
        check(CaptureGeometry.fitFrame(1000, 1920, false, 1060, 1920) == CaptureGeometry.FrameFit.Mismatch, "smaller frame is never stretched: mismatch")
        check(CaptureGeometry.fitFrame(4000, 3000, false, 2000, 1500) == CaptureGeometry.FrameFit.Mismatch, "a frame far larger than announced is a mismatch, not a silent crop")
    }

    // --- Gallery -> Studio: a finished photo starts with every finishing stage neutral
    run {
        val n = HdrSettings().forImportedPhoto()
        check(!n.denoise && !n.sharpen && !n.grayWorldWb && n.toneDetail == 1f && n.shadowLift == 0f && n.highlightCompress == 0f && n.saturation == 1f, "imported photo starts neutral: no denoise/sharpen/WB, tone controls at 1.0 / 0")
        check(n == n.validated() && n.jpegQuality == HdrSettings().jpegQuality && n.includeLocation == HdrSettings().includeLocation, "neutral settings are valid and keep the user's quality/privacy choices")
    }

    println("memory budget checks: $checks, failures: $failures")
    return failures
}
private data class Q(val frames: Int, val w: Int, val h: Int, val label: String)
