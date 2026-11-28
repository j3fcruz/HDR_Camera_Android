package com.patronhubdevs.intelligenthdr.imaging.hdr

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Raw JNI surface. Status codes mirror phcie_c.h. Buffers MUST be direct, native-order, float32. */
internal object NativeHdr {
    init { System.loadLibrary("phcie_jni") }

    @JvmStatic external fun nativeFuse(
        frames: Array<ByteBuffer>, times: FloatArray, isos: FloatArray, w: Int, h: Int,
        alignMode: Int, threads: Int, tileRows: Int, cancelHandle: Long,
        out: ByteBuffer, outMask: ByteBuffer?, outGhostFraction: FloatArray?,
    ): Int
    @JvmStatic external fun nativeTonemap(radiance: ByteBuffer, w: Int, h: Int, outSrgb: ByteBuffer): Int
    @JvmStatic external fun nativeFinish(
        radiance: ByteBuffer, w: Int, h: Int, ints: IntArray, floats: FloatArray, outSrgb: ByteBuffer,
    ): Int
    /** malloc-backed direct buffer outside the Java heap; null when invalid or out of native memory. */
    @JvmStatic external fun nativeAlloc(bytes: Long): ByteBuffer?
    /** Frees a [nativeAlloc] buffer; returns the bytes freed or -1 if it was not a direct buffer. Exactly once per buffer. */
    @JvmStatic external fun nativeFree(buf: ByteBuffer): Long
    @JvmStatic external fun nativeAllocatedBytes(): Long
    @JvmStatic external fun nativeAllocatedBuffers(): Long
    @JvmStatic external fun nativeNeonEnabled(): Int
    @JvmStatic external fun nativeCancelCreate(): Long
    @JvmStatic external fun nativeCancelSet(handle: Long)
    @JvmStatic external fun nativeCancelDestroy(handle: Long)
}

enum class AlignMode(val code: Int) { None(0), Translation(1), Similarity(2) }

sealed interface HdrResult {
    data class Ok(val ghostFraction: Float) : HdrResult
    data object Cancelled : HdrResult
    data class Failed(val code: Int, val message: String) : HdrResult
}

/** Cancellation token with deterministic cleanup. */
class CancelToken : AutoCloseable {
    internal val handle: Long = NativeHdr.nativeCancelCreate()
    @Volatile private var closed = false
    @Volatile var isCancelled: Boolean = false
        private set
    fun cancel() { synchronized(this) { isCancelled = true; if (!closed) NativeHdr.nativeCancelSet(handle) } }
    /** Must not be called while a native call using this token is still running. */
    override fun close() { synchronized(this) { if (!closed) { closed = true; NativeHdr.nativeCancelDestroy(handle) } } }
}

/**
 * Native (malloc) buffers for frames and radiance. WHY NOT ByteBuffer.allocateDirect: on Android its memory is a non-movable
 * byte[] inside the ART heap, so a 4K float-RGB frame (3840*2160*3*4 = 99,532,800 B, +19 B of array overhead = the 99,532,819-byte
 * allocation in the field crash) counts against the 256 MB heap limit and a 5-frame bracket needs several times that.
 * Ownership: whoever calls [allocate] owns the buffer and must call [free] exactly once ([FloatBufferPool] does this).
 * A freed buffer must never be touched again; [free] makes a second call a no-op for the same wrapper (see [Owned]).
 */
object NativeBuffers {
    /** Thrown when native memory is exhausted. A normal exception, so the pipeline can report it instead of crashing the process. */
    class OutOfNativeMemory(bytes: Long) : RuntimeException("could not allocate $bytes bytes of native memory")

    /** Allocates [bytes] of 64-byte-aligned native memory in native byte order. Throws [OutOfNativeMemory]. */
    fun allocate(bytes: Long): ByteBuffer {
        require(bytes in 1..(1L shl 31)) { "invalid native allocation size $bytes" }
        val b = NativeHdr.nativeAlloc(bytes) ?: throw OutOfNativeMemory(bytes)
        return b.order(ByteOrder.nativeOrder())
    }
    /** Frees a buffer from [allocate]. Returns bytes freed. The caller must not use [buf] (or any duplicate/slice of it) afterwards. */
    fun free(buf: ByteBuffer): Long = NativeHdr.nativeFree(buf)
    /** Bytes / buffers currently allocated through [allocate] and not yet freed (process-wide). */
    fun allocatedBytes(): Long = NativeHdr.nativeAllocatedBytes()
    fun allocatedBuffers(): Long = NativeHdr.nativeAllocatedBuffers()
}

object HdrEngine {
    /**
     * Java-heap-accounted direct buffer (see [NativeBuffers] for why that is dangerous on Android). Only for SMALL buffers and tests.
     * Frame-sized buffers must come from [NativeBuffers.allocate] via [com.patronhubdevs.intelligenthdr.camera.capture.FloatBufferPool].
     */
    fun allocateFloats(count: Int): ByteBuffer =
        ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())

    /** Fuses n float32 RGB sRGB frames in place (no copies). [out] is w*h*3 floats; [mask] optional w*h floats. */
    fun fuse(
        frames: List<ByteBuffer>, exposureSeconds: FloatArray, iso: FloatArray, w: Int, h: Int,
        align: AlignMode = AlignMode.Similarity, threads: Int = 0, tileRows: Int = 32,
        cancel: CancelToken? = null, out: ByteBuffer, mask: ByteBuffer? = null,
    ): HdrResult {
        require(frames.isNotEmpty() && exposureSeconds.size >= frames.size && iso.size >= frames.size)
        (frames + listOfNotNull(out, mask)).forEach {
            require(it.isDirect && it.order() == ByteOrder.nativeOrder()) { "buffers must be direct + native order" }
        }
        val ghost = FloatArray(1)
        val rc = NativeHdr.nativeFuse(
            frames.toTypedArray(), exposureSeconds, iso, w, h, align.code, threads, tileRows,
            cancel?.handle ?: 0L, out, mask, ghost,
        )
        return when (rc) {
            0 -> HdrResult.Ok(ghost[0])
            4 -> HdrResult.Cancelled
            1 -> HdrResult.Failed(rc, "invalid argument")
            2 -> HdrResult.Failed(rc, "processing error")
            else -> HdrResult.Failed(rc, "internal error")
        }
    }
}

/** Mirrors phcie_finish_params. Defaults match the C++ FinishParams defaults. */
data class FinishOptions(
    val whiteBalance: Boolean = true,
    val manualGains: FloatArray? = null,            // [r, g, b]; overrides auto WB
    val ccm: FloatArray? = null,                    // row-major 3x3
    val denoise: Boolean = true, val noiseA: Float = 0f, val noiseB: Float = 1e-6f, val denoiseStrength: Float = 1f,
    val toneTargetRange: Float = 50f, val toneSaturation: Float = 0.9f, val toneDetailGain: Float = 1f,
    val toneShadowLift: Float = 0f, val toneHighlightCompress: Float = 0f,
    val sharpen: Boolean = true, val sharpenAmount: Float = 0.6f, val sharpenRadius: Int = 2,
    val sharpenThreshold: Float = 0.02f, val sharpenMaxOvershoot: Float = 0.06f,
    val threads: Int = 0,
    /** 0 = scale to the image's own brightest area (fresh HDR radiance). 1.0 = fixed display white, for an already finished photo opened in the Studio. */
    val toneWhiteLevel: Float = 0f,
)

/** Options for rendering an ALREADY finished photo: fixed display white (1.0) and no dynamic-range compression, so neutral sliders reproduce the file. */
fun FinishOptions.forSavedPhoto(): FinishOptions = copy(toneWhiteLevel = 1f, toneTargetRange = 1.0e6f)

object HdrFinisher {
    fun isNeonEnabled(): Boolean = NativeHdr.nativeNeonEnabled() == 1

    /** radiance/out: direct native-order float32 RGB buffers of w*h*3 floats. Returns HdrResult. */
    fun finish(radiance: ByteBuffer, w: Int, h: Int, o: FinishOptions, out: ByteBuffer): HdrResult {
        require(radiance.isDirect && out.isDirect && radiance.order() == ByteOrder.nativeOrder() && out.order() == ByteOrder.nativeOrder())
        require(o.manualGains == null || o.manualGains.size == 3) { "manualGains must have 3 entries" }
        require(o.ccm == null || o.ccm.size == 9) { "ccm must have 9 entries" }
        val ints = intArrayOf(
            if (o.whiteBalance) 1 else 0, if (o.manualGains != null) 1 else 0, if (o.ccm != null) 1 else 0,
            if (o.denoise) 1 else 0, if (o.sharpen) 1 else 0, o.sharpenRadius, o.threads,
        )
        val g = o.manualGains ?: floatArrayOf(1f, 1f, 1f)
        val m = o.ccm ?: floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val floats = FloatArray(24)
        g.copyInto(floats, 0); m.copyInto(floats, 3)
        floats[12] = o.noiseA; floats[13] = o.noiseB; floats[14] = o.denoiseStrength
        floats[15] = o.toneTargetRange; floats[16] = o.toneSaturation; floats[17] = o.toneDetailGain
        floats[18] = o.toneShadowLift; floats[19] = o.toneHighlightCompress
        floats[20] = o.sharpenAmount; floats[21] = o.sharpenThreshold; floats[22] = o.sharpenMaxOvershoot; floats[23] = o.toneWhiteLevel
        return when (val rc = NativeHdr.nativeFinish(radiance, w, h, ints, floats, out)) {
            0 -> HdrResult.Ok(0f)
            1 -> HdrResult.Failed(rc, "invalid argument")
            2 -> HdrResult.Failed(rc, "processing error")
            else -> HdrResult.Failed(rc, "internal error")
        }
    }
}
