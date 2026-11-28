package com.patronhubdevs.intelligenthdr.imaging.hdr

import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Pixel format bridges between Android bitmaps (packed ARGB ints) and the engine's float32 RGB buffers. Pure JVM, unit tested. */
object ImageConversion {
    private const val CHUNK = 4096
    /** Rows converted per band by the bitmap bridges: keeps the temporary Java-heap IntArray at ~[BAND_PIXELS] pixels (1 MiB) whatever the image size. */
    const val BAND_PIXELS = 262_144
    fun bandRows(width: Int): Int = maxOf(1, BAND_PIXELS / maxOf(1, width))

    /** Writes [count] pixels from [argb] as float RGB in [0,1] into [dest] starting at pixel [destPixelOffset]. Alpha is ignored. */
    fun argbToFloatRgb(argb: IntArray, count: Int, dest: ByteBuffer, destPixelOffset: Int = 0) {
        require(count in 0..argb.size) { "count out of range" }
        require(dest.capacity() >= (destPixelOffset + count) * 12L) { "destination buffer too small" }
        val fb = dest.duplicate().order(dest.order()).asFloatBuffer()
        fb.position(destPixelOffset * 3)
        val chunk = FloatArray(CHUNK * 3)
        var i = 0
        while (i < count) {
            val n = minOf(CHUNK, count - i)
            for (k in 0 until n) {
                val p = argb[i + k]
                chunk[3 * k] = ((p shr 16) and 0xFF) / 255f
                chunk[3 * k + 1] = ((p shr 8) and 0xFF) / 255f
                chunk[3 * k + 2] = (p and 0xFF) / 255f
            }
            fb.put(chunk, 0, n * 3)
            i += n
        }
    }

    /** sRGB transfer function inverse for the 256 8-bit levels (IEC 61966-2-1). Used to turn a saved JPEG back into linear light for the HDR Studio. */
    private val SRGB_TO_LINEAR = FloatArray(256) { i ->
        val c = i / 255.0
        (if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)).toFloat()
    }
    fun srgbLevelToLinear(level: Int): Float = SRGB_TO_LINEAR[level and 0xFF]

    /** Like [argbToFloatRgb] but writes LINEAR light (sRGB decoded), the engine's finishing input. Alpha is ignored. */
    fun argbToLinearRgb(argb: IntArray, count: Int, dest: ByteBuffer, destPixelOffset: Int = 0) {
        require(count in 0..argb.size) { "count out of range" }
        require(destPixelOffset >= 0 && dest.capacity() >= (destPixelOffset + count) * 12L) { "destination buffer too small" }
        val fb = dest.duplicate().order(dest.order()).asFloatBuffer()
        fb.position(destPixelOffset * 3)
        val chunk = FloatArray(CHUNK * 3)
        var i = 0
        while (i < count) {
            val n = minOf(CHUNK, count - i)
            for (k in 0 until n) {
                val p = argb[i + k]
                chunk[3 * k] = SRGB_TO_LINEAR[(p shr 16) and 0xFF]
                chunk[3 * k + 1] = SRGB_TO_LINEAR[(p shr 8) and 0xFF]
                chunk[3 * k + 2] = SRGB_TO_LINEAR[p and 0xFF]
            }
            fb.put(chunk, 0, n * 3)
            i += n
        }
    }

    /** Converts [count] float RGB pixels from [src] to opaque packed ARGB, clamping to [0,1] (NaN becomes 0) and rounding to nearest. */
    fun floatRgbToArgb(src: ByteBuffer, count: Int, out: IntArray, srcPixelOffset: Int = 0) {
        require(count in 0..out.size) { "count out of range" }
        require(srcPixelOffset >= 0 && src.capacity() >= (srcPixelOffset + count) * 12L) { "source buffer too small" }
        val fb = src.duplicate().order(src.order()).asFloatBuffer()
        fb.position(srcPixelOffset * 3)
        val chunk = FloatArray(CHUNK * 3)
        var i = 0
        fun q(v: Float): Int = if (!(v > 0f)) 0 else if (v >= 1f) 255 else (v * 255f).roundToInt()
        while (i < count) {
            val n = minOf(CHUNK, count - i)
            fb.get(chunk, 0, n * 3)
            for (k in 0 until n) out[i + k] = (0xFF shl 24) or (q(chunk[3 * k]) shl 16) or (q(chunk[3 * k + 1]) shl 8) or q(chunk[3 * k + 2])
            i += n
        }
    }
}
