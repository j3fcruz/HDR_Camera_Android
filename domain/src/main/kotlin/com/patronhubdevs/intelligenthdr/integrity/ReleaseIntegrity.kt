package com.patronhubdevs.intelligenthdr.integrity

/** The independently distributed release manifest (JSON, produced by scripts/release_integrity.py from the FINAL SIGNED APK). Never contains secrets. */
data class ReleaseManifest(
    val publisher: String, val appName: String, val packageId: String, val versionName: String, val versionCode: Long,
    val apkFile: String, val apkSha256: String, val signingCertSha256: String, val buildTimestampUtc: String, val channel: String,
)

enum class IntegrityStatus(val label: String) {
    VERIFIED("VERIFIED — HASH AND SIGNATURE MATCH"),
    HASH_MISMATCH("HASH MISMATCH"),
    SIGNATURE_MISMATCH("SIGNATURE MISMATCH"),
    MANIFEST_MISSING("MANIFEST MISSING"),
    MANIFEST_INVALID("MANIFEST INVALID"),
    IDENTITY_MISMATCH("MANIFEST IS FOR A DIFFERENT APP OR VERSION"),
    INVALID_APK("INVALID APK"),
}

/**
 * Comparison logic only. It proves nothing by itself: an APK cannot vouch for itself, so the manifest must come from an official channel that is
 * independent of the APK being checked, and the hash and certificate being compared must be computed from the real file / package, never read from the APK's own text.
 */
object ReleaseIntegrity {
    private const val MAX_MANIFEST_CHARS = 64 * 1024
    private val HEX64 = Regex("[0-9a-f]{64}")

    /** Lower-case 64-digit hex, or null. Accepts the colon or space separated forms printed by apksigner / keytool. */
    fun normalizeHex(text: String?): String? = text?.lowercase()?.filter { !it.isWhitespace() && it != ':' }?.takeIf { HEX64.matches(it) }

    /** Groups of [group] digits separated by spaces, for reading aloud or comparing by eye. Not for copying (copy the plain hex). */
    fun formatHex(hex: String, group: Int = 8): String = hex.chunked(group).joinToString(" ")

    /** Parses and validates a manifest. Null for anything that is not a complete, well-formed manifest (never throws). */
    fun parseManifest(json: String?): ReleaseManifest? {
        if (json == null || json.length > MAX_MANIFEST_CHARS) return null
        val m = FlatJson.parse(json) ?: return null
        fun s(k: String) = (m[k] as? String)?.takeIf { it.isNotBlank() }
        val apk = normalizeHex(s("apkSha256")) ?: return null
        val cert = normalizeHex(s("signingCertSha256")) ?: return null
        val code = (m["versionCode"] as? Long)?.takeIf { it > 0 } ?: return null
        return ReleaseManifest(
            s("publisher") ?: return null, s("appName") ?: return null, s("packageId") ?: return null, s("versionName") ?: return null, code,
            s("apkFile") ?: return null, apk, cert, s("buildTimestampUtc") ?: return null, s("channel") ?: return null,
        )
    }

    /** [apkSha256] / [certSha256] are what was computed from the installed or supplied APK; null or malformed means the APK could not be read. */
    fun verify(manifest: ReleaseManifest?, apkSha256: String?, certSha256: String?, packageId: String, versionName: String, versionCode: Long): IntegrityStatus {
        if (manifest == null) return IntegrityStatus.MANIFEST_MISSING
        val apk = normalizeHex(apkSha256) ?: return IntegrityStatus.INVALID_APK
        val cert = normalizeHex(certSha256) ?: return IntegrityStatus.INVALID_APK
        if (manifest.packageId != packageId || manifest.versionName != versionName || manifest.versionCode != versionCode) return IntegrityStatus.IDENTITY_MISMATCH
        if (apk != manifest.apkSha256) return IntegrityStatus.HASH_MISMATCH
        if (cert != manifest.signingCertSha256) return IntegrityStatus.SIGNATURE_MISMATCH
        return IntegrityStatus.VERIFIED
    }
}

/** Minimal strict parser for ONE flat JSON object whose values are strings, integers, booleans or null. Anything else (nesting, arrays, fractions, trailing text) returns null. */
internal object FlatJson {
    fun parse(text: String): Map<String, Any?>? {
        val p = P(text)
        return try { p.obj().also { p.ws(); if (p.i != text.length) return null } } catch (_: IllegalStateException) { null }
    }

    private class P(val t: String) {
        var i = 0
        fun ws() { while (i < t.length && t[i].isWhitespace()) i++ }
        fun fail(): Nothing = throw IllegalStateException()
        fun expect(c: Char) { ws(); if (i >= t.length || t[i] != c) fail(); i++ }
        fun obj(): Map<String, Any?> {
            expect('{'); val out = LinkedHashMap<String, Any?>(); ws()
            if (i < t.length && t[i] == '}') { i++; return out }
            while (true) {
                ws(); val k = str(); expect(':'); ws()
                if (out.containsKey(k)) fail()          // duplicate keys are ambiguous: reject
                out[k] = value()
                ws(); if (i >= t.length) fail()
                when (t[i++]) { ',' -> continue; '}' -> return out; else -> fail() }
            }
        }
        fun value(): Any? {
            if (i >= t.length) fail()
            return when {
                t[i] == '"' -> str()
                t.startsWith("true", i) -> { i += 4; true }
                t.startsWith("false", i) -> { i += 5; false }
                t.startsWith("null", i) -> { i += 4; null }
                t[i] == '-' || t[i].isDigit() -> { val s = i; if (t[i] == '-') i++; while (i < t.length && t[i].isDigit()) i++; t.substring(s, i).toLongOrNull() ?: fail() }
                else -> fail()
            }
        }
        fun str(): String {
            if (i >= t.length || t[i] != '"') fail(); i++
            val sb = StringBuilder()
            while (true) {
                if (i >= t.length) fail()
                val c = t[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= t.length) fail()
                        when (val e = t[i++]) {
                            '"', '\\', '/' -> sb.append(e); 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                            'u' -> { if (i + 4 > t.length) fail(); sb.append(t.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail()); i += 4 }
                            else -> fail()
                        }
                    }
                    c < ' ' -> fail()
                    else -> sb.append(c)
                }
            }
        }
    }
}
