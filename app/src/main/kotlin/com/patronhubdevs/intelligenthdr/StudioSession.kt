package com.patronhubdevs.intelligenthdr

import android.graphics.Bitmap
import com.patronhubdevs.intelligenthdr.camera.capture.FloatBufferPool
import com.patronhubdevs.intelligenthdr.camera.capture.HdrFused
import com.patronhubdevs.intelligenthdr.camera.x.CapturedJpeg
import com.patronhubdevs.intelligenthdr.imaging.hdr.FinishOptions
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrFinisher
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrResult
import com.patronhubdevs.intelligenthdr.imaging.hdr.forSavedPhoto
import com.patronhubdevs.intelligenthdr.imaging.hdr.ImageConversion
import java.nio.ByteBuffer

/**
 * The last fused HDR capture, kept as linear radiance so the HDR Studio can re-render it with different tone/denoise/sharpen
 * settings without capturing again. Holds two native buffers (radiance + one render target); [close] frees both (and the pool).
 */
class StudioSession private constructor(
    private val radiance: ByteBuffer, val width: Int, val height: Int, val ghostFraction: Float,
    private val fused: HdrFused?, private val pool: FloatBufferPool,
    val baseJpeg: CapturedJpeg?, val exifTags: Map<String, String>, val planSummary: String,
    /** True when the session was built from a saved (already finished) photo instead of a fresh capture. */
    val imported: Boolean,
) : AutoCloseable {
    /** A fresh capture: the fused linear radiance of [fused]. */
    constructor(fused: HdrFused, pool: FloatBufferPool, baseJpeg: CapturedJpeg?, exifTags: Map<String, String>, planSummary: String) :
        this(fused.buffer, fused.width, fused.height, fused.ghostFraction, fused, pool, baseJpeg, exifTags, planSummary, false)

    companion object {
        /**
         * A saved photo: [radiance] already holds its pixels as LINEAR light (acquired from [pool], which must have 2 buffers).
         * [source] is the decoded JPEG (kept for the before/after comparison). The session owns [radiance] and the pool from here on.
         */
        fun fromSavedPhoto(radiance: ByteBuffer, width: Int, height: Int, pool: FloatBufferPool, source: CapturedJpeg?, exifTags: Map<String, String>, label: String): StudioSession =
            StudioSession(radiance, width, height, 0f, null, pool, source, exifTags, label, true)
    }
    private val renderBuffer: ByteBuffer = pool.acquire()
    private var closed = false

    /** Renders the stored radiance with [options] and returns a new bitmap (caller owns it). Safe to call repeatedly; never modifies the radiance. */
    @Synchronized
    fun render(options: FinishOptions): Bitmap {
        check(!closed) { "studio session is closed" }
        // A saved photo is already tone-mapped: fixed white at 1.0 and no range compression, so neutral sliders reproduce the file.
        val o = if (imported) options.forSavedPhoto() else options
        val r = HdrFinisher.finish(radiance, width, height, o, renderBuffer)
        check(r is HdrResult.Ok) { "rendering failed: $r" }
        // Band by band: the temporary IntArray stays ~1 MiB whatever the image size (a whole-frame IntArray was 4 B/px of Java heap).
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val rows = ImageConversion.bandRows(width)
            val px = IntArray(width * minOf(rows, height))
            var y = 0
            while (y < height) {
                val n = minOf(rows, height - y)
                ImageConversion.floatRgbToArgb(renderBuffer, width * n, px, y * width)
                bmp.setPixels(px, 0, width, 0, y, width, n)
                y += n
            }
            return bmp
        } catch (t: Throwable) { bmp.recycle(); throw t }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        pool.release(renderBuffer)
        if (fused != null) fused.close() else pool.release(radiance)
        pool.close()          // the session is the pool's last owner: free every native buffer now instead of waiting for the GC
    }
}
