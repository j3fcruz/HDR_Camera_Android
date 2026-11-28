package com.patronhubdevs.intelligenthdr.camera.capture

import com.patronhubdevs.intelligenthdr.imaging.hdr.AlignMode
import com.patronhubdevs.intelligenthdr.imaging.hdr.CancelToken
import com.patronhubdevs.intelligenthdr.imaging.hdr.FinishOptions
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrEngine
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrFinisher
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrResult
import com.patronhubdevs.intelligenthdr.imaging.hdr.NativeBuffers
import java.nio.ByteBuffer
import java.util.Collections
import java.util.IdentityHashMap

/** Source of frame-sized buffers. The real one is [NativeAllocator] (malloc, outside the Java heap); tests inject counting fakes. */
interface BufferAllocator {
    fun allocate(bytes: Long): ByteBuffer
    /** Called exactly once per buffer returned by [allocate]. */
    fun free(buffer: ByteBuffer)
}
object NativeAllocator : BufferAllocator {
    override fun allocate(bytes: Long): ByteBuffer = NativeBuffers.allocate(bytes)
    override fun free(buffer: ByteBuffer) { NativeBuffers.free(buffer) }
}

/**
 * Bounded pool of float32 RGB buffers (w*h*3 floats) in NATIVE memory (not the Java heap, see [NativeBuffers]).
 * Ownership rules: [acquire] hands a buffer to exactly one owner; [release] returns it (double release and foreign buffers are rejected);
 * [trim] frees idle buffers back to the OS; [close] frees everything idle and makes later releases free immediately, so no path
 * can leak native memory or keep a buffer alive after the owner is gone. A released buffer must never be touched again.
 */
class FloatBufferPool(val width: Int, val height: Int, val maxBuffers: Int, private val allocator: BufferAllocator = NativeAllocator) {
    init { require(width > 0 && height > 0 && maxBuffers >= 1) }
    private val free = ArrayDeque<ByteBuffer>()
    private val out = Collections.newSetFromMap(IdentityHashMap<ByteBuffer, Boolean>())
    private var closed = false
    var created = 0; private set
    /** Bytes of one buffer. */
    val bufferBytes: Long get() = width.toLong() * height * 12L
    @get:Synchronized val outstanding: Int get() = out.size
    /** Idle buffers still allocated (they hold memory until [trim] or [close]). */
    @get:Synchronized val idle: Int get() = free.size
    /** Buffers currently allocated by this pool (in use + idle). */
    @get:Synchronized val allocatedBuffers: Int get() = out.size + free.size
    @get:Synchronized val allocatedBytes: Long get() = allocatedBuffers * bufferBytes
    /** High-water mark of [allocatedBytes] over the pool's life. */
    @get:Synchronized var peakAllocatedBytes: Long = 0L; private set
    @get:Synchronized val isClosed: Boolean get() = closed

    @Synchronized fun acquire(): ByteBuffer {
        check(!closed) { "buffer pool is closed" }
        check(out.size < maxBuffers) { "buffer pool exhausted ($maxBuffers)" }
        val b = free.removeLastOrNull() ?: allocator.allocate(bufferBytes).also { created++ }
        b.clear(); out.add(b)
        peakAllocatedBytes = maxOf(peakAllocatedBytes, allocatedBytes)
        return b
    }
    @Synchronized fun release(b: ByteBuffer) {
        require(out.remove(b)) { "buffer was not acquired from this pool (or already released)" }
        if (closed) allocator.free(b) else free.addLast(b)
    }
    /** Frees idle buffers beyond [retain]; in-use buffers are untouched. Call as soon as a stage no longer needs its inputs. */
    @Synchronized fun trim(retain: Int = 0) {
        while (free.size > retain) allocator.free(free.removeLast())
    }
    /** Frees every idle buffer now and every in-use buffer when it is released. Idempotent. */
    @Synchronized fun close() {
        closed = true
        while (free.isNotEmpty()) allocator.free(free.removeLast())
    }
}

/** Camera adapter port (CameraX / Camera2 implement it). Must fill [into] completely with display-referred float32 RGB in [0,1]. */
fun interface BracketFrameSource { fun capture(index: Int, shot: BracketShot, into: ByteBuffer): CaptureOutcome }
sealed interface CaptureOutcome {
    data object Ok : CaptureOutcome
    data class Failed(val message: String) : CaptureOutcome
}

/** Native engine port, so failure paths can be injected in tests. [NativeHdrBackend] is the real implementation. */
interface HdrBackend {
    fun fuse(frames: List<ByteBuffer>, exposureSeconds: FloatArray, iso: FloatArray, w: Int, h: Int, align: AlignMode, threads: Int, cancel: CancelToken, out: ByteBuffer): HdrResult
    fun finishInPlace(buffer: ByteBuffer, w: Int, h: Int, options: FinishOptions): HdrResult
}
object NativeHdrBackend : HdrBackend {
    override fun fuse(frames: List<ByteBuffer>, exposureSeconds: FloatArray, iso: FloatArray, w: Int, h: Int, align: AlignMode, threads: Int, cancel: CancelToken, out: ByteBuffer) =
        HdrEngine.fuse(frames, exposureSeconds, iso, w, h, align, threads, 32, cancel, out, null)
    override fun finishInPlace(buffer: ByteBuffer, w: Int, h: Int, options: FinishOptions) = HdrFinisher.finish(buffer, w, h, options, buffer)
}

enum class Stage { CONFIG, CAPTURE, FUSE, FINISH }

/** Owns one pooled buffer holding the finished sRGB image. Close it (use{}) to return the buffer to the pool; double close is safe. */
class HdrOutput internal constructor(val buffer: ByteBuffer, val width: Int, val height: Int, val ghostFraction: Float, private val pool: FloatBufferPool) : AutoCloseable {
    private var closed = false
    @Synchronized override fun close() { if (!closed) { closed = true; pool.release(buffer) } }
}

sealed interface WorkflowResult {
    class Success(val output: HdrOutput) : WorkflowResult
    data object Cancelled : WorkflowResult
    data class Failed(val stage: Stage, val message: String) : WorkflowResult
}

/** Fused linear radiance held in a pooled buffer (units of the median-exposure frame). Close to return the buffer. */
class HdrFused internal constructor(val buffer: ByteBuffer, val width: Int, val height: Int, val ghostFraction: Float, private val pool: FloatBufferPool) : AutoCloseable {
    private var closed = false
    @Synchronized override fun close() { if (!closed) { closed = true; pool.release(buffer) } }
}

sealed interface FuseResult {
    class Success(val fused: HdrFused) : FuseResult
    data object Cancelled : FuseResult
    data class Failed(val stage: Stage, val message: String) : FuseResult
}

private sealed interface FuseOutcome {
    class Ok(val out: ByteBuffer, val ghost: Float) : FuseOutcome
    data object Cancelled : FuseOutcome
    data class Failed(val stage: Stage, val message: String) : FuseOutcome
}

/**
 * Capture N bracketed frames -> native fusion -> native finishing, with bounded native memory.
 * Fused radiance is in units of the median-exposure frame (see the normalisation note in [captureAndFuse]).
 *  - [run] finishes IN PLACE on the fusion buffer (lowest memory) and returns the finished sRGB image.
 *  - [fuseOnly] keeps the radiance so the caller can render it repeatedly with different finishing options (HDR Studio).
 * Input frames are returned to the pool as soon as fusion ends, and every exit path (success, failure, cancellation, exception)
 * releases what it acquired.
 */
class HdrCaptureWorkflow(private val pool: FloatBufferPool, private val backend: HdrBackend = NativeHdrBackend) {

    fun run(
        plan: List<BracketShot>, source: BracketFrameSource, cancel: CancelToken,
        options: FinishOptions = FinishOptions(), align: AlignMode = AlignMode.Similarity, threads: Int = 0,
        onProgress: (Stage, Float) -> Unit = { _, _ -> },
    ): WorkflowResult {
        when (val f = captureAndFuse(plan, source, cancel, align, threads, onProgress)) {
            FuseOutcome.Cancelled -> return WorkflowResult.Cancelled
            is FuseOutcome.Failed -> return WorkflowResult.Failed(f.stage, f.message)
            is FuseOutcome.Ok -> {
                var handedOver = false
                try {
                    if (cancel.isCancelled) return WorkflowResult.Cancelled
                    when (val r = backend.finishInPlace(f.out, pool.width, pool.height, options)) {
                        is HdrResult.Ok -> {}
                        HdrResult.Cancelled -> return WorkflowResult.Cancelled
                        is HdrResult.Failed -> return WorkflowResult.Failed(Stage.FINISH, "finishing failed (${r.code}): ${r.message}")
                    }
                    onProgress(Stage.FINISH, 1f)
                    handedOver = true
                    return WorkflowResult.Success(HdrOutput(f.out, pool.width, pool.height, f.ghost, pool))
                } catch (t: Throwable) {
                    return WorkflowResult.Failed(Stage.FINISH, "unexpected ${t.javaClass.simpleName}: ${t.message}")
                } finally {
                    if (!handedOver) pool.release(f.out)
                }
            }
        }
    }

    /** Capture + fuse only. The caller owns the returned [HdrFused] and renders it with [HdrFinisher] (out-of-place). */
    fun fuseOnly(
        plan: List<BracketShot>, source: BracketFrameSource, cancel: CancelToken,
        align: AlignMode = AlignMode.Similarity, threads: Int = 0, onProgress: (Stage, Float) -> Unit = { _, _ -> },
    ): FuseResult = when (val f = captureAndFuse(plan, source, cancel, align, threads, onProgress)) {
        FuseOutcome.Cancelled -> FuseResult.Cancelled
        is FuseOutcome.Failed -> FuseResult.Failed(f.stage, f.message)
        is FuseOutcome.Ok -> FuseResult.Success(HdrFused(f.out, pool.width, pool.height, f.ghost, pool))
    }

    private fun captureAndFuse(
        plan: List<BracketShot>, source: BracketFrameSource, cancel: CancelToken, align: AlignMode, threads: Int,
        onProgress: (Stage, Float) -> Unit,
    ): FuseOutcome {
        val n = plan.size
        if (n !in 1..15) return FuseOutcome.Failed(Stage.CONFIG, "bracket size must be 1..15 (was $n)")
        if (pool.maxBuffers < n + 1) return FuseOutcome.Failed(Stage.CONFIG, "buffer pool too small: need ${n + 1}, have ${pool.maxBuffers}")
        if (cancel.isCancelled) return FuseOutcome.Cancelled

        val frames = ArrayList<ByteBuffer>(n)
        var out: ByteBuffer? = null
        var handedOver = false
        var stage = Stage.CAPTURE
        try {
            for ((i, shot) in plan.withIndex()) {
                if (cancel.isCancelled) return FuseOutcome.Cancelled
                val buf = pool.acquire().also { frames += it }
                val r = try { source.capture(i, shot, buf) } catch (t: Throwable) { return FuseOutcome.Failed(Stage.CAPTURE, "capture $i threw ${t.javaClass.simpleName}: ${t.message}") }
                if (r is CaptureOutcome.Failed) return FuseOutcome.Failed(Stage.CAPTURE, "capture $i failed: ${r.message}")
                onProgress(Stage.CAPTURE, 0.5f * (i + 1) / n)
            }
            if (cancel.isCancelled) return FuseOutcome.Cancelled
            stage = Stage.FUSE
            out = pool.acquire()
            // Radiance units: the engine reports radiance per unit of (seconds * ISO/100). Passing raw shutter times would scale the
            // image by the metered exposure (e.g. 60x at 1/60 s) and make the denoise noise model (variance = a*L + b) mean something
            // different for every capture. Normalise to the plan's MEDIAN exposure so the fused image is in units of the middle frame.
            val light = DoubleArray(n) { plan[it].exposureTimeNs.toDouble() * plan[it].iso }
            val median = light.sorted()[n / 2]
            val times = FloatArray(n) { (light[it] / median).toFloat() }   // relative exposure of frame i = times[i] * iso[i] / 100
            val iso = FloatArray(n) { 100f }
            val fused = backend.fuse(frames, times, iso, pool.width, pool.height, align, threads, cancel, out)
            // Inputs are no longer needed: give them back BEFORE any finishing pass to keep peak native memory low.
            frames.forEach { pool.release(it) }; frames.clear()
            pool.trim(0)                                  // ...and hand their memory back to the OS right now, not at the next GC
            val ghost = when (fused) {
                is HdrResult.Ok -> fused.ghostFraction
                HdrResult.Cancelled -> return FuseOutcome.Cancelled
                is HdrResult.Failed -> return FuseOutcome.Failed(Stage.FUSE, "fusion failed (${fused.code}): ${fused.message}")
            }
            onProgress(Stage.FUSE, 0.8f)
            handedOver = true
            return FuseOutcome.Ok(out, ghost)
        } catch (t: Throwable) {
            return FuseOutcome.Failed(stage, if (t is NativeBuffers.OutOfNativeMemory || t is OutOfMemoryError) "not enough memory (${t.message})" else "unexpected ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            frames.forEach { pool.release(it) }
            if (!handedOver) { out?.let { pool.release(it) }; pool.trim(0) }
        }
    }
}
