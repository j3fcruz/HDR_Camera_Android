package com.patronhubdevs.intelligenthdr.core.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream

data class SavedMedia(val uri: Uri, val displayName: String)
data class MediaItem(val uri: Uri, val displayName: String, val dateAddedSec: Long, val sizeBytes: Long, val width: Int, val height: Int)

/**
 * Scoped-storage image I/O. Writes are atomic from the gallery's point of view: the row is IS_PENDING (API 29+) until the
 * stream is fully written, and a failed write deletes the row instead of leaving a corrupt image behind.
 * API < 29 needs WRITE_EXTERNAL_STORAGE (declare with maxSdkVersion=28 in the manifest) and lands in the default Pictures folder.
 */
class MediaStoreWriter(private val resolver: ContentResolver) {

    fun saveImage(displayName: String, mimeType: String, relativeDir: String = "PatronHubDevs", write: (OutputStream) -> Unit): SavedMedia {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$relativeDir")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("MediaStore insert failed")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("cannot open output stream")).use(write)
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return SavedMedia(uri, displayName)
    }

    /** Newest first. On API >= 29 restricted to Pictures/[relativeDir]. */
    fun listImages(relativeDir: String = "PatronHubDevs"): List<MediaItem> {
        val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT)
        val (sel, args) = if (Build.VERSION.SDK_INT >= 29) "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf("Pictures/$relativeDir%") else null to null
        val out = ArrayList<MediaItem>()
        resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID); val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val iDate = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED); val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val iW = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH); val iH = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            while (c.moveToNext()) out += MediaItem(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(iId)),
                c.getString(iName).orEmpty(), c.getLong(iDate), c.getLong(iSize), c.getInt(iW), c.getInt(iH))
        }
        return out
    }

    /**
     * Deletes one of the app's images. On API 29+ Android refuses (SecurityException) to delete media this install did not create, for example photos
     * left by a previous install; that is reported as an [IOException] with a message the UI can show, instead of a generic failure.
     */
    fun delete(uri: Uri): Boolean = try {
        resolver.delete(uri, null, null) > 0
    } catch (e: SecurityException) {
        throw IOException("Android does not allow this app to delete that photo (it was created by another install). Delete it from your gallery app.", e)
    }

    /**
     * Copies capture metadata from [source] (e.g. the base exposure's JPEG) to [target]. GPS is copied ONLY when
     * [includeLocation] is true (privacy: off by default). Returns the tags that were copied.
     */
    fun copyExif(source: Uri, target: Uri, includeLocation: Boolean = false): List<String> {
        val tags = mutableListOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_FLASH,
        )
        if (Build.VERSION.SDK_INT >= 24) tags += ExifInterface.TAG_ISO_SPEED_RATINGS
        if (includeLocation) tags += listOf(ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF)
        val copied = mutableListOf<String>()
        resolver.openFileDescriptor(source, "r")?.use { src ->
            resolver.openFileDescriptor(target, "rw")?.use { dst ->
                val a = ExifInterface(src.fileDescriptor); val b = ExifInterface(dst.fileDescriptor)
                for (t in tags) a.getAttribute(t)?.let { b.setAttribute(t, it); copied += t }
                b.saveAttributes()
            }
        }
        return copied
    }

    /** EXIF tags worth carrying from a camera JPEG to a processed image. ORIENTATION is excluded on purpose (processed pixels are upright). GPS only when [includeLocation]. */
    fun readExifTags(jpeg: ByteArray, includeLocation: Boolean = false): Map<String, String> {
        val tags = mutableListOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH, ExifInterface.TAG_ISO_SPEED_RATINGS,
        )
        if (includeLocation) tags += listOf(ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF)
        val exif = ExifInterface(ByteArrayInputStream(jpeg))
        return tags.mapNotNull { t -> exif.getAttribute(t)?.let { t to it } }.toMap()
    }

    /** Writes [tags] into an already-saved image. Returns how many were written. */
    fun applyExif(target: Uri, tags: Map<String, String>): Int {
        if (tags.isEmpty()) return 0
        resolver.openFileDescriptor(target, "rw")?.use { fd ->
            val e = ExifInterface(fd.fileDescriptor)
            tags.forEach { (k, v) -> e.setAttribute(k, v) }
            e.saveAttributes()
        } ?: throw IOException("cannot open $target for EXIF update")
        return tags.size
    }

    /** EXIF orientation value for pixels that still need [rotationDegrees] clockwise rotation to be upright. */
    fun orientationFor(rotationDegrees: Int): String = when (((rotationDegrees % 360) + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90; 180 -> ExifInterface.ORIENTATION_ROTATE_180; 270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }.toString()
}
