package com.patronhubdevs.intelligenthdr

import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import com.patronhubdevs.intelligenthdr.camera.capture.FloatBufferPool
import com.patronhubdevs.intelligenthdr.camera.x.CapturedJpeg
import com.patronhubdevs.intelligenthdr.camera.x.JpegFrames
import com.patronhubdevs.intelligenthdr.core.media.MediaStoreWriter
import com.patronhubdevs.intelligenthdr.settings.BudgetDecision
import com.patronhubdevs.intelligenthdr.settings.HdrMemoryBudget
import java.io.ByteArrayInputStream

/**
 * Opens a photo from the gallery in the HDR Studio. A saved photo is an 8-bit, already tone-mapped JPEG, so there is no HDR radiance to
 * recover: the pixels are decoded from sRGB to linear light and the Studio's finishing stages (tone, noise, sharpness, colour) are applied on top.
 * The original file is never modified; saving always creates a new photo. Memory: two native buffers (source + render target) at the photo's
 * size, planned by [HdrMemoryBudget] first, so a large photo is scaled down (with a notice) or refused instead of crashing.
 * Blocking: call from the pipeline thread.
 */
object StudioImport {
    private const val MAX_FILE_BYTES = 48 * 1024 * 1024

    /** Throws [IllegalStateException] with a user-readable message when the photo cannot be opened. */
    fun open(app: Context, media: MediaStoreWriter, uri: Uri, displayName: String, includeLocation: Boolean): StudioSession {
        val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream(1 shl 20); val buf = ByteArray(64 * 1024); var total = 0
            while (true) { val n = input.read(buf); if (n < 0) break; total += n; check(total <= MAX_FILE_BYTES) { "This photo is too large to open in the Studio." }; out.write(buf, 0, n) }
            out.toByteArray()
        } ?: error("The photo could not be opened.")
        val raw = JpegFrames.rawSize(bytes) ?: error("This file is not a readable photo.")
        val orientation = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) { ExifInterface.ORIENTATION_ROTATE_90 -> 90; ExifInterface.ORIENTATION_ROTATE_180 -> 180; ExifInterface.ORIENTATION_ROTATE_270 -> 270; else -> 0 }
        val upW = if (degrees % 180 != 0) raw.second else raw.first; val upH = if (degrees % 180 != 0) raw.first else raw.second

        val go = when (val d = HdrMemoryBudget.decide(upW, upH, 1, MemoryProbe.snapshot(app))) {
            is BudgetDecision.Reject -> error("Not enough free memory to open this photo in the Studio. Close other apps and try again.")
            is BudgetDecision.Proceed -> d
        }
        val pool = FloatBufferPool(go.width, go.height, 2)
        var radiance: java.nio.ByteBuffer? = null
        try {
            radiance = pool.acquire()
            val bmp = JpegFrames.decodeUpright(bytes, degrees, go.width, go.height) ?: error("This file is not a readable photo.")
            try {
                check(bmp.width == go.width && bmp.height == go.height) { "decoded ${bmp.width}x${bmp.height}, expected ${go.width}x${go.height}" }
                JpegFrames.toLinearRgb(bmp, radiance)
            } finally { bmp.recycle() }
            val exif = runCatching { media.readExifTags(bytes, includeLocation) }.getOrDefault(emptyMap())
            val label = "Edited from $displayName" + (go.notice?.let { " ($it)" } ?: "")
            val session = StudioSession.fromSavedPhoto(radiance, go.width, go.height, pool, CapturedJpeg(bytes, degrees, raw.first, raw.second), exif, label)
            radiance = null          // owned by the session now
            return session
        } catch (t: Throwable) {
            radiance?.let { runCatching { pool.release(it) } }
            pool.close()
            throw t
        }
    }
}
