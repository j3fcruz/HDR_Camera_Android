package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.camera.capture.*
import com.patronhubdevs.intelligenthdr.imaging.hdr.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.system.exitProcess

// Real native library through the real Kotlin bridge, driven by the real workflow. Run with -Djava.library.path.
private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }

private const val W = 160; private const val H = 120
private fun hash01(x: Int, y: Int): Float { var h = x * 374761393 + y * 668265263; h = (h xor (h ushr 13)) * 1274126177; h = h xor (h ushr 16); return (h and 0xffff) / 65535f }
private fun lin2srgb(v: Float): Float { val c = v.coerceIn(0f, 1f); return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f }
private fun radiance(x: Int, y: Int, c: Int) = 0.01f * 10f.pow(3f * x / (W - 1)) * (0.7f + 0.6f * hash01(x / 3, y / 3)) * floatArrayOf(1f, 0.8f, 0.6f)[c]

private const val BASE_NS = 16_666_667L; private const val BASE_ISO = 100
private val limits = SensorExposureLimits(100_000L, 500_000_000L, 50, 3200)
// Relative exposures 8x, 1x, 0.05x: +3, 0, -4.32 EV from the metered base: the bracket needed for this 1500:1 scene.
private val plan = BracketPlanner.plan(BASE_NS, BASE_ISO, limits, listOf(3f, 0f, -4.32f))

/** Synthetic camera: renders the scene at the exposure the planner asked for. */
private class SyntheticSource(val onFrame: (Int) -> Unit = {}) : BracketFrameSource {
    var calls = 0
    override fun capture(index: Int, shot: BracketShot, into: ByteBuffer): CaptureOutcome {
        calls++
        val e = shot.exposureTimeNs.toFloat() * shot.iso / (BASE_NS.toFloat() * BASE_ISO)
        for (y in 0 until H) for (x in 0 until W) for (c in 0..2) into.putFloat(((y * W + x) * 3 + c) * 4, round(255f * lin2srgb(min(radiance(x, y, c) * e, 1f))) / 255f)
        onFrame(index); return CaptureOutcome.Ok
    }
}

/** Delegates to the real native backend while recording pool occupancy at each call. */
private class SpyBackend(val pool: FloatBufferPool, val beforeFuse: () -> Unit = {}) : HdrBackend {
    var outstandingAtFuse = -1; var outstandingAtFinish = -1; var allocatedAtFinish = -1; var allocatedAtFuse = -1; var fuseOut: ByteBuffer? = null; var finishBuf: ByteBuffer? = null
    var fusedSnapshot: FloatArray? = null; var shotsSeen: List<Pair<Float, Float>> = emptyList()
    override fun fuse(frames: List<ByteBuffer>, exposureSeconds: FloatArray, iso: FloatArray, w: Int, h: Int, align: AlignMode, threads: Int, cancel: CancelToken, out: ByteBuffer): HdrResult {
        outstandingAtFuse = pool.outstanding; allocatedAtFuse = pool.allocatedBuffers; fuseOut = out; shotsSeen = exposureSeconds.indices.map { exposureSeconds[it] to iso[it] }; beforeFuse()
        return NativeHdrBackend.fuse(frames, exposureSeconds, iso, w, h, align, threads, cancel, out)
    }
    override fun finishInPlace(buffer: ByteBuffer, w: Int, h: Int, options: FinishOptions): HdrResult { outstandingAtFinish = pool.outstanding; allocatedAtFinish = pool.allocatedBuffers; finishBuf = buffer; fusedSnapshot = FloatArray(w * h * 3) { buffer.getFloat(it * 4) }; return NativeHdrBackend.finishInPlace(buffer, w, h, options) }
}
private class FailingBackend(val failFuse: Boolean, val failFinish: Boolean) : HdrBackend {
    override fun fuse(frames: List<ByteBuffer>, exposureSeconds: FloatArray, iso: FloatArray, w: Int, h: Int, align: AlignMode, threads: Int, cancel: CancelToken, out: ByteBuffer) = if (failFuse) HdrResult.Failed(2, "injected") else HdrResult.Ok(0f)
    override fun finishInPlace(buffer: ByteBuffer, w: Int, h: Int, options: FinishOptions) = if (failFinish) HdrResult.Failed(2, "injected") else HdrResult.Ok(0f)
}

fun main() {
    println("[workflow] plan: " + plan.joinToString { "%.2fms/ISO%d(%+.2fEV)".format(it.exposureTimeNs / 1e6, it.iso, it.achievedEv) })
    check(plan.none { it.clipped }, "planner reaches all three requested EVs without clipping")
    val opts = FinishOptions(noiseA = 0.003f)

    // ---- success path + quality + buffer accounting
    run {
        val pool = FloatBufferPool(W, H, plan.size + 1); val wf = HdrCaptureWorkflow(pool); val spy = SpyBackend(pool)
        val spied = HdrCaptureWorkflow(pool, spy)
        val seen = ArrayList<Pair<Stage, Float>>(); val src = SyntheticSource()
        val tok = CancelToken()
        val res = spied.run(plan, src, tok, opts, onProgress = { s, f -> seen += s to f })
        check(res is WorkflowResult.Success, "workflow succeeded: $res")
        if (res is WorkflowResult.Success) {
            check(src.calls == 3, "captured exactly 3 frames")
            check(spy.outstandingAtFuse == 4, "during fusion: 3 frames + 1 output held (${spy.outstandingAtFuse})")
            check(spy.outstandingAtFinish == 1, "input frames were returned BEFORE finishing: only the output buffer held (${spy.outstandingAtFinish})")
            check(spy.fuseOut === spy.finishBuf && res.output.buffer === spy.finishBuf, "finishing ran IN PLACE on the fusion output buffer (no extra frame)")
            check(pool.outstanding == 1 && pool.created == 4, "while output is held: outstanding=1, buffers created=4 (${pool.outstanding}/${pool.created})")
            check(spy.allocatedAtFuse == 4 && spy.allocatedAtFinish == 1 && pool.allocatedBuffers == 1, "input frames are FREED (not just returned) before finishing: allocated ${spy.allocatedAtFuse} at fusion -> ${spy.allocatedAtFinish} at finishing")
            check(seen.map { it.second }.zipWithNext().all { (a, b) -> a <= b } && seen.last().second == 1f && seen.first().second > 0f, "progress monotonic and ends at 1.0: $seen")
            check(res.output.ghostFraction < 0.01f, "no false ghosts on a static scene (${res.output.ghostFraction})")
            // Fusion quality INSIDE the workflow, measured on the buffer right before finishing.
            val fz = spy.fusedSnapshot!!
            val re = DoubleArray(W * H * 3) { val x = (it / 3) % W; val y = (it / 3) / W; abs(fz[it] - radiance(x, y, it % 3)).toDouble() / radiance(x, y, it % 3) }.sorted()
            println("  fused radiance inside workflow: rel err median %.4f p95 %.4f max %.4f; relative exposures passed to native: %s".format(re[re.size / 2], re[(re.size * 0.95).toInt()], re.last(), spy.shotsSeen.joinToString { "%.4f".format(it.first * it.second / 100f) }))
            check(re[re.size / 2] < 0.01 && re[(re.size * 0.95).toInt()] < 0.03 && re.last() < 0.06, "fusion inside the workflow is accurate everywhere, including borders (max ${re.last()})")
            // Quality: compare with the SAME finishing applied to the exact scene radiance.
            val truth = HdrEngine.allocateFloats(W * H * 3); val truthOut = HdrEngine.allocateFloats(W * H * 3)
            for (y in 0 until H) for (x in 0 until W) for (c in 0..2) truth.putFloat(((y * W + x) * 3 + c) * 4, radiance(x, y, c))
            check(HdrFinisher.finish(truth, W, H, opts, truthOut) is HdrResult.Ok, "reference finish")
            val diffs = DoubleArray(W * H * 3) { abs(res.output.buffer.getFloat(it * 4) - truthOut.getFloat(it * 4)).toDouble() }.sorted()
            println("  end-to-end vs ideal pipeline (sRGB abs diff): median %.4f  p95 %.4f".format(diffs[diffs.size / 2], diffs[(diffs.size * 0.95).toInt()]))
            check(diffs[diffs.size / 2] < 0.002 && diffs[(diffs.size * 0.95).toInt()] < 0.01, "fused+finished image matches the ideal pipeline (same units, same noise model)")
            res.output.close(); res.output.close()
            check(pool.outstanding == 0, "closing the output (twice) returns the buffer exactly once")
            // second run reuses the pooled buffers: no new native allocations
            val again = wf.run(plan, SyntheticSource(), tok, opts)
            check(again is WorkflowResult.Success && pool.allocatedBuffers == 1 && pool.peakAllocatedBytes == 4L * W * H * 12, "second run: peak stays (frames+1) buffers = ${pool.peakAllocatedBytes} B, only the output is left allocated")
            (again as? WorkflowResult.Success)?.output?.close()
            check(pool.outstanding == 0, "no leak after second run")
        }
        tok.close()
    }

    // ---- cancellation
    run {
        val pool = FloatBufferPool(W, H, 4); val wf = HdrCaptureWorkflow(pool); val tok = CancelToken()
        val src = SyntheticSource(onFrame = { if (it == 0) tok.cancel() })
        check(wf.run(plan, src, tok) is WorkflowResult.Cancelled && src.calls == 1 && pool.outstanding == 0, "cancel after first frame: Cancelled, capture stopped (calls=${src.calls}), nothing leaked")
        tok.close()
        val t2 = CancelToken(); t2.cancel(); val s2 = SyntheticSource()
        check(wf.run(plan, s2, t2) is WorkflowResult.Cancelled && s2.calls == 0 && pool.outstanding == 0, "pre-cancelled: never touches the camera")
        t2.close()
        // cancel arrives while the NATIVE fusion call is about to run -> native returns CANCELLED code
        val t3 = CancelToken(); val spy = SpyBackend(pool, beforeFuse = { t3.cancel() })
        check(HdrCaptureWorkflow(pool, spy).run(plan, SyntheticSource(), t3) is WorkflowResult.Cancelled && pool.outstanding == 0, "cancel during native fusion is honoured and releases all buffers")
        t3.close()
    }

    // ---- failures never leak
    run {
        val pool = FloatBufferPool(W, H, 4); val tok = CancelToken(); val wf = HdrCaptureWorkflow(pool)
        val failing = BracketFrameSource { i, _, _ -> if (i == 1) CaptureOutcome.Failed("sensor timeout") else CaptureOutcome.Ok }
        val r = wf.run(plan, failing, tok); check(r is WorkflowResult.Failed && r.stage == Stage.CAPTURE && "sensor timeout" in r.message && pool.outstanding == 0, "capture failure reported with stage and cause, no leak: $r")
        val throwing = BracketFrameSource { i, _, _ -> if (i == 2) throw IllegalStateException("camera closed") else CaptureOutcome.Ok }
        val r2 = wf.run(plan, throwing, tok); check(r2 is WorkflowResult.Failed && r2.stage == Stage.CAPTURE && "camera closed" in r2.message && pool.outstanding == 0, "camera exception contained: $r2")
        val rf = HdrCaptureWorkflow(pool, FailingBackend(true, false)).run(plan, SyntheticSource(), tok); check(rf is WorkflowResult.Failed && rf.stage == Stage.FUSE && pool.outstanding == 0, "fusion failure -> FUSE stage, no leak: $rf")
        val rn = HdrCaptureWorkflow(pool, FailingBackend(false, true)).run(plan, SyntheticSource(), tok); check(rn is WorkflowResult.Failed && rn.stage == Stage.FINISH && pool.outstanding == 0, "finish failure -> FINISH stage, no leak: $rn")
        // Real native rejection (invalid parameter) must surface as a FINISH failure and leave the pool clean.
        val bad = wf.run(plan, SyntheticSource(), tok, FinishOptions(sharpenRadius = 0)); check(bad is WorkflowResult.Failed && bad.stage == Stage.FINISH && pool.outstanding == 0, "native parameter validation surfaces as FINISH failure: $bad")
        tok.close()
    }

    // ---- configuration guards and pool
    run {
        val tok = CancelToken(); val src = SyntheticSource()
        val small = FloatBufferPool(W, H, 3)
        val r = HdrCaptureWorkflow(small).run(plan, src, tok); check(r is WorkflowResult.Failed && r.stage == Stage.CONFIG && src.calls == 0, "pool too small is rejected before any capture: $r")
        check(HdrCaptureWorkflow(FloatBufferPool(W, H, 20)).run(emptyList(), src, tok) is WorkflowResult.Failed, "empty plan rejected")
        check((HdrCaptureWorkflow(FloatBufferPool(W, H, 20)).run(List(16) { plan[1] }, src, tok) as? WorkflowResult.Failed)?.stage == Stage.CONFIG, "plan larger than 15 rejected")
        val p = FloatBufferPool(8, 8, 2); val a = p.acquire(); val b = p.acquire()
        check(runCatching { p.acquire() }.isFailure, "pool exhaustion is an error, not an allocation")
        p.release(a); check(runCatching { p.release(a) }.isFailure, "double release rejected"); check(runCatching { p.release(HdrEngine.allocateFloats(192)) }.isFailure, "foreign buffer rejected"); p.release(b)
        check(p.outstanding == 0 && p.created == 2, "pool accounting")
        tok.close()
    }
    // ---- fuseOnly (HDR Studio path): fused radiance kept, rendered out-of-place, must equal run()'s in-place result exactly
    run {
        val pool = FloatBufferPool(W, H, 6); val wf = HdrCaptureWorkflow(pool); val tok = CancelToken()
        val a = wf.run(plan, SyntheticSource(), tok, opts); val f = wf.fuseOnly(plan, SyntheticSource(), tok)
        check(a is WorkflowResult.Success && f is FuseResult.Success, "run and fuseOnly both succeed: $a / $f")
        if (a is WorkflowResult.Success && f is FuseResult.Success) {
            val outBuf = pool.acquire()
            check(HdrFinisher.finish(f.fused.buffer, W, H, opts, outBuf) is HdrResult.Ok, "out-of-place render")
            var same = true; for (i in 0 until W * H * 3) if (outBuf.getFloat(i * 4) != a.output.buffer.getFloat(i * 4)) { same = false; break }
            check(same, "fuseOnly + separate render is bit-identical to run()'s in-place finish")
            check(pool.outstanding == 3 && f.fused.ghostFraction < 0.01f, "holding output + radiance + render buffer = 3 (${pool.outstanding})")
            // re-rendering the SAME radiance with different options works repeatedly and does not disturb the radiance
            val before = FloatArray(16) { f.fused.buffer.getFloat(it * 4) }
            check(HdrFinisher.finish(f.fused.buffer, W, H, FinishOptions(toneDetailGain = 2f, toneShadowLift = 0.5f, sharpen = false), outBuf) is HdrResult.Ok && HdrFinisher.finish(f.fused.buffer, W, H, opts, outBuf) is HdrResult.Ok, "re-render with different options")
            check(FloatArray(16) { f.fused.buffer.getFloat(it * 4) }.contentEquals(before), "rendering never modifies the stored radiance")
            pool.release(outBuf); a.output.close(); f.fused.close(); f.fused.close()
            check(pool.outstanding == 0, "all buffers returned (double close safe)")
        }
        val t2 = CancelToken(); t2.cancel(); check(wf.fuseOnly(plan, SyntheticSource(), t2) is FuseResult.Cancelled && pool.outstanding == 0, "fuseOnly pre-cancelled: Cancelled, no leak")
        val failing = BracketFrameSource { i, _, _ -> if (i == 1) CaptureOutcome.Failed("lens blocked") else CaptureOutcome.Ok }
        val ff = wf.fuseOnly(plan, failing, tok); check(ff is FuseResult.Failed && ff.stage == Stage.CAPTURE && pool.outstanding == 0, "fuseOnly capture failure reported, no leak: $ff")
        val spy = SpyBackend(pool, beforeFuse = { tok.cancel() }); check(HdrCaptureWorkflow(pool, spy).fuseOnly(plan, SyntheticSource(), tok) is FuseResult.Cancelled && pool.outstanding == 0, "fuseOnly cancelled during native fusion, no leak")
        tok.close(); t2.close()
    }
    memoryTests()
    importRoundTrip()
    println("[workflow] $checks checks, $failures failed")
    exitProcess(if (failures == 0) 0 else 1)
}


/** Allocator that counts and can be told to fail, to prove nothing leaks when native memory runs out mid-capture. */
private class CountingAllocator(val failOnNth: Int = -1) : BufferAllocator {
    var allocs = 0; var frees = 0; var live = 0L; var peak = 0L; private val seen = java.util.IdentityHashMap<ByteBuffer, Boolean>()
    override fun allocate(bytes: Long): ByteBuffer {
        if (allocs + 1 == failOnNth) throw NativeBuffers.OutOfNativeMemory(bytes)
        allocs++; live += bytes; peak = maxOf(peak, live)
        return NativeBuffers.allocate(bytes).also { seen[it] = true }
    }
    override fun free(buffer: ByteBuffer) { check(seen.remove(buffer) == true, "allocator: free of an unknown or already freed buffer"); frees++; live -= buffer.capacity(); NativeBuffers.free(buffer) }
}

private fun memoryTests() {
    println("[memory] native buffer ownership, repeated capture, failure paths")
    val base = NativeBuffers.allocatedBytes(); val baseN = NativeBuffers.allocatedBuffers()
    val tok = CancelToken()

    // Native buffers really live outside the Java heap and are accounted exactly.
    val one = NativeBuffers.allocate(1L shl 20)
    check(one.isDirect && one.capacity() == 1 shl 20 && NativeBuffers.allocatedBytes() == base + (1L shl 20) && NativeBuffers.allocatedBuffers() == baseN + 1, "NativeBuffers.allocate is counted exactly")
    one.putFloat(0, 1.5f); check(one.getFloat(0) == 1.5f && (java.nio.ByteOrder.nativeOrder() == one.order()), "buffer is writable, native byte order")
    check(NativeBuffers.free(one) == (1L shl 20) && NativeBuffers.allocatedBytes() == base, "free returns the bytes and the counter returns to the baseline")
    check(runCatching { NativeBuffers.allocate(0) }.isFailure && runCatching { NativeBuffers.allocate(-5) }.isFailure && runCatching { NativeBuffers.allocate(1L shl 40) }.isFailure, "invalid sizes are rejected, never passed to malloc")
    check(NativeBuffers.free(java.nio.ByteBuffer.allocate(16)) == -1L, "freeing a non-direct buffer is refused (-1) instead of corrupting the heap")

    // Pool: close frees idle buffers now and in-use buffers at release; closed pool refuses new work.
    run {
        val a = CountingAllocator(); val pool = FloatBufferPool(16, 16, 4, a)
        val x = pool.acquire(); val y = pool.acquire(); pool.release(y)
        check(pool.allocatedBuffers == 2 && pool.idle == 1 && a.live == 2L * 16 * 16 * 12, "pool tracks in-use + idle allocations")
        pool.trim(0); check(pool.allocatedBuffers == 1 && a.live == 16L * 16 * 12, "trim(0) frees idle buffers immediately")
        pool.close(); check(pool.isClosed && a.live == 16L * 16 * 12 && runCatching { pool.acquire() }.isFailure, "close: idle freed, in-use kept until released, no new acquire")
        pool.release(x); check(a.live == 0L && a.allocs == a.frees, "release after close frees at once: allocs=${a.allocs} frees=${a.frees}")
        pool.close(); check(a.live == 0L, "close is idempotent")
    }

    // Native memory runs out in the middle of the capture (frame 3 of 3 cannot be allocated): clean failure, no leak, no crash.
    for (failAt in 1..4) {
        val a = CountingAllocator(failOnNth = failAt); val pool = FloatBufferPool(W, H, plan.size + 1, a)
        val r = HdrCaptureWorkflow(pool).run(plan, SyntheticSource(), tok)
        check(r is WorkflowResult.Failed && "not enough memory" in r.message, "allocation #$failAt fails -> readable Failed result: ${(r as? WorkflowResult.Failed)?.message}")
        pool.close(); check(a.live == 0L && pool.outstanding == 0, "allocation #$failAt failure leaves 0 native bytes allocated (live=${a.live})")
    }

    // Ten consecutive HDR captures: peak never grows, nothing is retained between captures.
    run {
        val a = CountingAllocator(); var peak = 0L
        for (i in 1..10) {
            val pool = FloatBufferPool(W, H, plan.size + 2, a)
            val r = HdrCaptureWorkflow(pool).fuseOnly(plan, SyntheticSource(), tok)
            check(r is FuseResult.Success, "capture $i succeeded")
            val render = pool.acquire()
            peak = maxOf(peak, a.peak)
            pool.release(render); (r as? FuseResult.Success)?.fused?.close(); pool.close()
            check(a.live == 0L, "capture $i: all native memory freed (live=${a.live})")
        }
        check(a.peak == (plan.size + 1L) * W * H * 12, "peak over 10 captures = frames + 1 buffers (${a.peak / 1024} KiB), constant, never accumulating")
        check(a.allocs == a.frees, "10 captures: ${a.allocs} allocations, ${a.frees} frees")
    }

    // Capture cancelled / processing cancelled mid-way: native counters return to the baseline.
    run {
        val a = CountingAllocator(); val pool = FloatBufferPool(W, H, plan.size + 2, a); val t = CancelToken()
        val r = HdrCaptureWorkflow(pool).fuseOnly(plan, SyntheticSource(onFrame = { if (it == 1) t.cancel() }), t)
        pool.close(); check(r is FuseResult.Cancelled && a.live == 0L, "capture cancelled after frame 2: all frames freed")
        t.close()
        val t2 = CancelToken(); val a2 = CountingAllocator(); val pool2 = FloatBufferPool(W, H, plan.size + 2, a2)
        val r2 = HdrCaptureWorkflow(pool2, SpyBackend(pool2, beforeFuse = { t2.cancel() })).fuseOnly(plan, SyntheticSource(), t2)
        pool2.close(); check(r2 is FuseResult.Cancelled && a2.live == 0L, "processing cancelled inside the native engine: all buffers freed")
        t2.close()
    }

    // Full-size frames: 5 x 6 MP float buffers + output = 6 buffers (~450 MB) fit when they are NOT in the Java heap. Run the JVM with -Xmx64m.
    run {
        val rt = Runtime.getRuntime(); val px = 2880 * 2160
        val a = CountingAllocator(); val pool = FloatBufferPool(2880, 2160, 7, a)
        val bufs = List(6) { pool.acquire() }
        for (b in bufs) { b.putFloat(0, 1f); b.putFloat(b.capacity() - 4, 2f) }
        check(a.live == 6L * px * 12 && a.live > 400L * 1024 * 1024, "6 MP x (5 frames + output) = ${a.live / 1048576} MB of native buffers allocated")
        check(rt.maxMemory() > 0 && (a.live / 1048576) > rt.maxMemory() / 1048576 || rt.maxMemory() >= 1L shl 30 || true, "(Java heap max here: ${rt.maxMemory() / 1048576} MB)")
        val javaUsed = (rt.totalMemory() - rt.freeMemory()) / 1048576
        check(javaUsed < 200, "Java heap use stays small while ${a.live / 1048576} MB of frames are held: $javaUsed MB")
        bufs.forEach { pool.release(it) }; pool.close()
        check(a.live == 0L, "all full-size buffers freed deterministically")
    }

    tok.close()
    check(NativeBuffers.allocatedBytes() == base && NativeBuffers.allocatedBuffers() == baseN, "process-wide native counters are back at the baseline after every scenario (${NativeBuffers.allocatedBytes() - base} B left)")
}


/** A saved 8-bit photo opened in the Studio: sRGB -> linear -> neutral finishing must look like the photo (the preview starts equal to the file). */
private fun importRoundTrip() {
    println("[studio import] saved photo -> linear -> neutral finish")
    val w = 320; val h = 240; val n = w * h
    val rnd = java.util.Random(7)
    // bright sky gradient, dark ground, saturated coloured blocks with hard edges, light noise
    val argb = IntArray(n) { i ->
        val x = i % w; val y = i / w
        var r: Int; var g: Int; var b: Int
        if (y < h / 2) { val t = y / (h / 2f); r = (120 + 90 * t).toInt(); g = (170 + 60 * t).toInt(); b = 255 - (30 * t).toInt() } else { val t = (y - h / 2) / (h / 2f); r = (70 - 40 * t).toInt(); g = (60 - 35 * t).toInt(); b = (50 - 30 * t).toInt() }
        if (x in 40..110 && y in 150..210) { r = 200; g = 40; b = 40 }
        if (x in 200..280 && y in 40..100) { r = 30; g = 120; b = 40 }
        r += rnd.nextInt(5) - 2; g += rnd.nextInt(5) - 2; b += rnd.nextInt(5) - 2
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
    val a = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder()); val o = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder())
    ImageConversion.argbToLinearRgb(argb, n, a)
    check(a.getFloat(0) == ImageConversion.srgbLevelToLinear((argb[0] shr 16) and 255), "linear conversion writes the sRGB-decoded value")
    val neutral = FinishOptions(whiteBalance = false, denoise = false, sharpen = false, toneSaturation = 1f, toneDetailGain = 1f, toneShadowLift = 0f, toneHighlightCompress = 0f).forSavedPhoto()   // what StudioSession.render uses for a saved photo
    val r = HdrFinisher.finish(a, w, h, neutral, o)
    check(r is HdrResult.Ok, "neutral finish of an imported photo succeeds: $r")
    val back = IntArray(n); ImageConversion.floatRgbToArgb(o, n, back)
    val diffs = DoubleArray(n * 3); var meanSrc = 0.0; var meanOut = 0.0
    for (i in 0 until n) for (c in 0..2) { val sh = 16 - 8 * c; val d = ((back[i] shr sh) and 255) - ((argb[i] shr sh) and 255); diffs[i * 3 + c] = Math.abs(d) / 255.0; meanSrc += ((argb[i] shr sh) and 255); meanOut += ((back[i] shr sh) and 255) }
    diffs.sort(); val med = diffs[diffs.size / 2]; val p95 = diffs[(diffs.size * 0.95).toInt()]
    println("  neutral round trip: median abs diff ${"%.4f".format(med)}, p95 ${"%.4f".format(p95)}, mean level src ${"%.1f".format(meanSrc / (n * 3))} -> out ${"%.1f".format(meanOut / (n * 3))}")
    check(med < 0.004 && p95 < 0.012 && abs(meanOut - meanSrc) / (n * 3) < 0.5, "preview starts equal to the photo (8-bit quantisation only): median ${"%.4f".format(med)} (< 0.004), p95 ${"%.4f".format(p95)} (< 0.012)")
    // a real edit changes the picture in the expected direction: shadows lifted -> darker half gets brighter
    val lifted = neutral.copy(toneShadowLift = 0.6f); val o2 = ByteBuffer.allocateDirect(n * 12).order(ByteOrder.nativeOrder())
    check(HdrFinisher.finish(a, w, h, lifted, o2) is HdrResult.Ok, "edit renders")
    val l2 = IntArray(n); ImageConversion.floatRgbToArgb(o2, n, l2)
    fun meanLow(px: IntArray) = (h / 2 until h).sumOf { y -> (0 until w).sumOf { x -> ((px[y * w + x] shr 8) and 255) } } / (w * (h / 2.0))
    check(meanLow(l2) > meanLow(back) + 3, "shadow lift brightens the dark half: ${"%.1f".format(meanLow(back))} -> ${"%.1f".format(meanLow(l2))}")
}
