package com.patronhubdevs.intelligenthdr.camera.x

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import com.patronhubdevs.intelligenthdr.imaging.hdr.ImageConversion
import java.nio.ByteBuffer

/** A JPEG exactly as the camera delivered it, plus how far it must be rotated clockwise to be upright. */
class CapturedJpeg(val bytes: ByteArray, val rotationDegrees: Int, val width: Int, val height: Int)

object JpegFrames {
    /**
     * Decodes and rotates to upright. Returns null if the bytes are not a decodable image. The caller owns (and should recycle) the bitmap.
     * [crop] (in the JPEG's own, unrotated pixels) decodes only that region: used when CameraX delivers the full stream and leaves the view-port crop to the app.
     * [targetWidth]/[targetHeight] (upright, > 0) request a smaller result for the memory-budget fallback: the JPEG is decoded with the
     * largest power-of-two subsample that still covers the target, then scaled and rotated in ONE createBitmap pass, so the peak is
     * one source bitmap + one target bitmap and never two full-size copies. Zero targets keep the camera resolution.
     */
    fun decodeUpright(bytes: ByteArray, rotationDegrees: Int, targetWidth: Int = 0, targetHeight: Int = 0, crop: Rect? = null): Bitmap? {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val swap = rot == 90 || rot == 270
        var sample = 1
        if (targetWidth > 0 && targetHeight > 0) {
            val (rw, rh) = if (crop != null) crop.width() to crop.height() else (rawSize(bytes) ?: return null)
            val srcW = if (swap) rh else rw; val srcH = if (swap) rw else rh
            while (srcW / (sample * 2) >= targetWidth && srcH / (sample * 2) >= targetHeight) sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inSampleSize = sample }
        val bmp = if (crop == null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) else {
            val d = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false) ?: return null
            try { d.decodeRegion(crop, opts) } finally { d.recycle() }
        } ?: return null
        val upW = if (swap) bmp.height else bmp.width; val upH = if (swap) bmp.width else bmp.height
        val scale = targetWidth > 0 && targetHeight > 0 && (upW != targetWidth || upH != targetHeight)
        if (rot == 0 && !scale) return bmp
        val m = Matrix()
        if (scale) m.postScale(targetWidth.toFloat() / upW, targetHeight.toFloat() / upH)   // axis-aligned scale, applied in the upright frame
        if (rot != 0) m.preRotate(rot.toFloat())                                             // rotate first (source frame), then scale
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    /** Stored (unrotated) width x height of the JPEG, read from its header without decoding pixels. */
    fun rawSize(bytes: ByteArray): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    /** Upright dimensions without decoding pixels. */
    fun uprightSize(bytes: ByteArray, rotationDegrees: Int): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        return if (((rotationDegrees % 180) + 180) % 180 == 90) o.outHeight to o.outWidth else o.outWidth to o.outHeight
    }

    /**
     * Copies [bitmap] into [into] as float RGB [0,1] (w*h*3 floats), band by band. Peak extra Java-heap memory is one IntArray of
     * ~[ImageConversion.BAND_PIXELS] pixels (1 MiB) regardless of the image size (the old full-frame IntArray was 4 B/px, 33 MB at 4K).
     */
    fun toFloatRgb(bitmap: Bitmap, into: ByteBuffer) {
        val w = bitmap.width; val h = bitmap.height
        require(into.capacity() >= w.toLong() * h * 12L) { "destination buffer too small" }
        val rows = ImageConversion.bandRows(w)
        val px = IntArray(w * minOf(rows, h))
        var y = 0
        while (y < h) {
            val n = minOf(rows, h - y)
            bitmap.getPixels(px, 0, w, 0, y, w, n)
            ImageConversion.argbToFloatRgb(px, w * n, into, y * w)
            y += n
        }
    }

    /** Same as [toFloatRgb] but decodes sRGB to linear light (for importing an already tone-mapped photo into the HDR Studio). */
    fun toLinearRgb(bitmap: Bitmap, into: ByteBuffer) {
        val w = bitmap.width; val h = bitmap.height
        require(into.capacity() >= w.toLong() * h * 12L) { "destination buffer too small" }
        val rows = ImageConversion.bandRows(w)
        val px = IntArray(w * minOf(rows, h))
        var y = 0
        while (y < h) {
            val n = minOf(rows, h - y)
            bitmap.getPixels(px, 0, w, 0, y, w, n)
            ImageConversion.argbToLinearRgb(px, w * n, into, y * w)
            y += n
        }
    }
}
