package com.patronhubdevs.intelligenthdr.settings

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the device has right now. All values in bytes. [javaHeapMaxBytes] is Runtime.maxMemory() (the ART growth limit, e.g. 256 MiB). */
data class MemorySnapshot(
    val javaHeapMaxBytes: Long, val javaHeapUsedBytes: Long, val systemAvailBytes: Long, val systemTotalBytes: Long, val lowRamDevice: Boolean,
)

/** Estimated memory of one HDR job (bytes). Native = malloc frame buffers + decoded bitmaps; Java = JPEG byte arrays and conversion bands. */
data class MemoryEstimate(
    val width: Int, val height: Int, val frames: Int,
    val frameBufferBytes: Long,          // one float32 RGB buffer
    val captureNativeBytes: Long,        // peak while capturing + fusing: (frames + 1) buffers + one decode in flight
    val finishNativeBytes: Long,         // peak after fusion: radiance + render buffer + output bitmap
    val javaTransientBytes: Long,        // peak Java heap needed by one frame (compressed JPEG + bands)
) {
    val pixels: Long get() = width.toLong() * height
    val peakNativeBytes: Long get() = max(captureNativeBytes, finishNativeBytes)
}

sealed interface BudgetDecision {
    /** Run with [width]x[height] and [frames]. [notice] is non-null when anything differs from the request: it MUST be shown to the user. */
    data class Proceed(val width: Int, val height: Int, val frames: Int, val estimate: MemoryEstimate, val notice: String?) : BudgetDecision
    data class Reject(val reason: String, val estimate: MemoryEstimate) : BudgetDecision
}

/**
 * Central memory budget for HDR capture (pure Kotlin, JVM-tested). It is evaluated BEFORE the first frame is taken and answers:
 * does the requested size x bracket fit in the Java heap and in native memory with a reserve left for the UI, camera and system?
 * If not, it picks the safest configuration in this order and says so: (1) smaller resolution (down to [MIN_PIXELS]), (2) fewer
 * bracket frames (down to [MIN_FRAMES]), (3) refuse with a clear reason. Nothing here relies on garbage collection.
 *
 * Memory model (per pixel): a float32 RGB buffer is 12 B. Capture + fusion holds frames + 1 buffers (inputs and output); decoding a
 * JPEG needs the decoded ARGB bitmap plus the rotated/scaled copy (8 B). After fusion the inputs are freed and finishing holds
 * radiance + render buffer (24 B) + the output bitmap (4 B).
 */
object HdrMemoryBudget {
    /** The product maximum: 6 MP (the HIGH preset, 2880x2160) for every aspect ratio. */
    const val MAX_PIXELS: Long = 2880L * 2160L
    /** Smallest automatic downgrade: the FAST preset (1600x1200). Below this the planner reduces frames instead. */
    const val MIN_PIXELS: Long = 1600L * 1200L
    const val MIN_FRAMES = 3
    /** Left for the app UI, camera pipeline, MediaStore/JPEG encoder and the rest of the system. */
    const val SYSTEM_RESERVE_BYTES: Long = 320L * 1_048_576L
    /** Share of (available - reserve) native memory one job may plan for; the rest absorbs allocator fragmentation and other apps. */
    const val NATIVE_USABLE_FRACTION = 0.80
    /** One job may never plan for more than this share of total RAM, even when much is currently free. */
    const val TOTAL_RAM_FRACTION = 0.45
    /** Share of the free Java heap one frame's transient arrays may take. */
    const val JAVA_USABLE_FRACTION = 0.50
    private const val BANDS_BYTES = 2L * 1_048_576L

    fun estimate(width: Int, height: Int, frames: Int): MemoryEstimate {
        require(width > 0 && height > 0 && frames >= 1) { "invalid size or frame count" }
        val px = width.toLong() * height
        val buf = px * 12L
        return MemoryEstimate(
            width, height, frames, buf,
            captureNativeBytes = (frames + 1L) * buf + px * 8L,
            finishNativeBytes = 2L * buf + px * 4L,
            javaTransientBytes = px * 2L + BANDS_BYTES,     // 16 bits/px is a conservative JPEG upper bound at quality >= 95
        )
    }

    fun nativeBudgetBytes(m: MemorySnapshot): Long {
        val byAvail = ((m.systemAvailBytes - SYSTEM_RESERVE_BYTES).coerceAtLeast(0) * NATIVE_USABLE_FRACTION).toLong()
        val byTotal = (m.systemTotalBytes * TOTAL_RAM_FRACTION).toLong()
        return min(byAvail, byTotal)
    }
    fun javaBudgetBytes(m: MemorySnapshot): Long = ((m.javaHeapMaxBytes - m.javaHeapUsedBytes).coerceAtLeast(0) * JAVA_USABLE_FRACTION).toLong()

    /** Largest pixel count that fits [frames] in [m], ignoring the product cap. 0 if nothing fits. */
    fun maxPixelsFor(frames: Int, m: MemorySnapshot): Long {
        val nativePerPx = max((frames + 1L) * 12L + 8L, 2L * 12L + 4L)
        val byNative = nativeBudgetBytes(m) / nativePerPx
        val byJava = max(0L, javaBudgetBytes(m) - BANDS_BYTES) / 2L
        return max(0L, min(byNative, byJava))
    }

    /** True when [e] fits both the native and the Java budget of [m]. */
    fun fits(e: MemoryEstimate, m: MemorySnapshot): Boolean = e.peakNativeBytes <= nativeBudgetBytes(m) && e.javaTransientBytes <= javaBudgetBytes(m)

    /**
     * Chooses the configuration for a capture whose camera frame is [width]x[height] (upright) with [requestedFrames] brackets.
     * The returned size keeps the aspect ratio, is even in both dimensions and never exceeds [MAX_PIXELS].
     */
    fun decide(width: Int, height: Int, requestedFrames: Int, m: MemorySnapshot): BudgetDecision {
        require(width > 0 && height > 0 && requestedFrames >= 1)
        val px = width.toLong() * height
        val wanted = min(px, MAX_PIXELS)
        val minFrames = min(requestedFrames, MIN_FRAMES)
        var f = requestedFrames
        while (f >= minFrames) {
            val fit = min(wanted, maxPixelsFor(f, m))
            if (fit >= min(wanted, MIN_PIXELS)) {
                val (w, h) = if (fit >= px) width to height else scaleTo(width, height, fit)
                val est = estimate(w, h, f)
                return BudgetDecision.Proceed(w, h, f, est, notice(width, height, requestedFrames, w, h, f))
            }
            f--
        }
        val need = estimate(width, height, requestedFrames)
        return BudgetDecision.Reject(
            "Not enough free memory for an HDR capture: ${mib(need.peakNativeBytes)} MB needed for $requestedFrames frames at ${mpx(px)} MP, " +
                "about ${mib(nativeBudgetBytes(m))} MB can be used right now (${mib(m.systemAvailBytes)} MB free). Close other apps or lower the bracket size in Settings.",
            need,
        )
    }

    /** Largest even-sided size with the aspect of [w]x[h] and at most [maxPixels] pixels. */
    fun scaleTo(w: Int, h: Int, maxPixels: Long): Pair<Int, Int> {
        require(w > 0 && h > 0 && maxPixels > 0)
        if (w.toLong() * h <= maxPixels && w % 2 == 0 && h % 2 == 0) return w to h
        val s = sqrt(maxPixels.toDouble() / (w.toDouble() * h)).coerceAtMost(1.0)
        var nw = max(2, ((w * s).toInt() / 2) * 2); var nh = max(2, ((h * s).toInt() / 2) * 2)
        while (nw.toLong() * nh > maxPixels && (nw > 2 || nh > 2)) { if (nw >= nh) nw -= 2 else nh -= 2 }   // rounding can overshoot by a few pixels
        return nw to nh
    }

    private fun mib(b: Long) = b / 1_048_576L
    private fun mpx(px: Long) = "%.1f".format(java.util.Locale.US, px / 1_000_000.0)
    private fun notice(w0: Int, h0: Int, f0: Int, w: Int, h: Int, f: Int): String? {
        val parts = ArrayList<String>()
        val p0 = w0.toLong() * h0
        if (w != w0 || h != h0) {
            parts += if (p0 > MAX_PIXELS && w.toLong() * h <= MAX_PIXELS && w.toLong() * h >= MAX_PIXELS * 0.9)
                "the camera offered ${mpx(p0)} MP, so the photo is limited to the 6 MP maximum (${w}x$h)"
            else "available memory is low, so the photo is ${w}x$h (${mpx(w.toLong() * h)} MP) instead of ${w0}x$h0 (${mpx(p0)} MP)"
        }
        if (f != f0) parts += "the bracket was reduced from $f0 to $f frames to fit in memory"
        return if (parts.isEmpty()) null else parts.joinToString("; ").replaceFirstChar { it.uppercase() } + "."
    }
}

/** One reading of the process's memory. All values in bytes; -1 = not available. */
data class MemorySample(
    val javaHeapUsed: Long, val javaHeapMax: Long, val nativeHeapAllocated: Long, val frameBufferBytes: Long,
    val retainedFrames: Int, val activeJobs: Int,
)

/** Peak/duration bookkeeping for one job. [sampler] reads the live process; tests inject a fake. Not thread-safe by design: one job thread. */
class JobMemoryTracker(private val sampler: () -> MemorySample, private val clockMs: () -> Long, val estimate: MemoryEstimate) {
    private val startMs = clockMs()
    var peakJavaHeapUsed = 0L; private set
    var peakNativeHeap = 0L; private set
    var peakFrameBuffers = 0L; private set
    var peakRetainedFrames = 0; private set
    var last: MemorySample = sampler(); private set
    init { fold(last) }

    private fun fold(s: MemorySample) {
        peakJavaHeapUsed = max(peakJavaHeapUsed, s.javaHeapUsed); peakNativeHeap = max(peakNativeHeap, s.nativeHeapAllocated)
        peakFrameBuffers = max(peakFrameBuffers, s.frameBufferBytes); peakRetainedFrames = max(peakRetainedFrames, s.retainedFrames)
    }
    /** Call at every stage boundary. */
    fun sample(): MemorySample { val s = sampler(); last = s; fold(s); return s }
    val durationMs: Long get() = clockMs() - startMs

    /** One line, no image data or paths: safe to log in debug builds. */
    fun summary(): String {
        fun mb(b: Long) = if (b < 0) "n/a" else "${b / 1_048_576L}MB"
        return "HDR ${estimate.width}x${estimate.height}x${estimate.frames}f est.native=${mb(estimate.peakNativeBytes)} " +
            "peak: java=${mb(peakJavaHeapUsed)}/${mb(last.javaHeapMax)} nativeHeap=${mb(peakNativeHeap)} frameBuf=${mb(peakFrameBuffers)} " +
            "retainedFrames=${peakRetainedFrames} activeJobs=${last.activeJobs} time=${durationMs}ms"
    }
}
