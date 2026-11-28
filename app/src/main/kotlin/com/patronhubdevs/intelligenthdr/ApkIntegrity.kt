package com.patronhubdevs.intelligenthdr

import android.content.Context
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Measures the INSTALLED app from the outside: SHA-256 of the installed base APK file and of the signing certificate Android recorded for it.
 * These are computed, never stored in the APK (an APK cannot contain its own hash). They prove nothing alone; compare them with an official manifest.
 */
object ApkIntegrity {
    data class Installed(val apkSha256: String?, val certSha256: String?, val apkSizeBytes: Long?, val splitInstall: Boolean)

    /** Blocking (reads the whole APK, tens of MB): call off the main thread. */
    fun read(ctx: Context): Installed {
        val info = ctx.applicationInfo
        val file = File(info.sourceDir)
        val apk = runCatching { sha256(file) }.getOrNull()
        val cert = runCatching {
            val sig = PackageInfoCompat.getSignatures(ctx.packageManager, ctx.packageName).firstOrNull()
            sig?.let { toHex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }
        }.getOrNull()
        return Installed(apk, cert, file.length().takeIf { it > 0 }, !info.splitSourceDirs.isNullOrEmpty())
    }

    /** Reads a small text document (a release manifest). Returns null if it cannot be read or is larger than 64 KiB. */
    fun readSmallText(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream(); val buf = ByteArray(4096); var total = 0
            while (true) {
                val n = input.read(buf); if (n < 0) break
                total += n; if (total > 64 * 1024) return@use null
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }.getOrNull()

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
        f.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return toHex(md.digest())
    }
    private fun toHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
