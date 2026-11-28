package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.integrity.*
import java.io.File

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }

fun runIntegrityTests(): Int {
    println("[release integrity]")
    val h = "ab".repeat(32); val other = "cd".repeat(32)
    check(ReleaseIntegrity.normalizeHex(h.uppercase()) == h, "hex is lower-cased")
    check(ReleaseIntegrity.normalizeHex("AB:".repeat(31) + "AB") == h, "apksigner colon form is accepted")
    check(ReleaseIntegrity.normalizeHex("ab ".repeat(31) + "ab") == h, "space separated form is accepted")
    for (bad in listOf(null, "", "zz", "ab".repeat(31), "ab".repeat(33), "g".repeat(64))) check(ReleaseIntegrity.normalizeHex(bad) == null, "rejects malformed digest: $bad")
    check(ReleaseIntegrity.formatHex(h) == List(8) { "abababab" }.joinToString(" "), "hex is grouped by 8 for reading")

    fun manifest(apk: String = h, cert: String = h, code: String = "26112605", pkg: String = "com.example.app", extra: String = "") =
        """{"schemaVersion":1,"publisher":"PatronHubDevs IT Services","appName":"Example","packageId":"$pkg","versionName":"2026.11.26.5","versionCode":$code,
            "apkFile":"a.apk","apkSha256":"$apk","signingCertSha256":"$cert","buildTimestampUtc":"2026-11-26T03:00:00Z","channel":"release"$extra}"""
    val m = ReleaseIntegrity.parseManifest(manifest())
    check(m != null && m.versionCode == 26112605L && m.apkSha256 == h && m.channel == "release", "a complete manifest parses")
    check(ReleaseIntegrity.parseManifest(null) == null && ReleaseIntegrity.parseManifest("") == null && ReleaseIntegrity.parseManifest("{") == null, "null / empty / truncated manifest is rejected")
    check(ReleaseIntegrity.parseManifest(manifest(apk = "abc")) == null, "short apk digest is rejected")
    check(ReleaseIntegrity.parseManifest(manifest(code = "\"26112605\"")) == null, "versionCode must be a number")
    check(ReleaseIntegrity.parseManifest(manifest(code = "0")) == null && ReleaseIntegrity.parseManifest(manifest(code = "-5")) == null, "versionCode must be positive")
    check(ReleaseIntegrity.parseManifest(manifest(extra = ",\"nested\":{\"a\":1}")) == null, "nested objects are rejected")
    check(ReleaseIntegrity.parseManifest(manifest(extra = ",\"channel\":\"x\"")) == null, "duplicate keys are rejected")
    check(ReleaseIntegrity.parseManifest(manifest() + " trailing") == null, "trailing text is rejected")
    check(ReleaseIntegrity.parseManifest(manifest().replace("\"publisher\":\"PatronHubDevs IT Services\",", "")) == null, "a missing field is rejected")
    check(ReleaseIntegrity.parseManifest(manifest().replace("Example", "Ex\\u00e4mple\\n")) ?.appName == "Exämple\n", "string escapes decode")
    check(ReleaseIntegrity.parseManifest("x".repeat(70_000)) == null, "oversized input is rejected")

    fun v(man: ReleaseManifest?, apk: String? = h, cert: String? = h, pkg: String = "com.example.app", name: String = "2026.11.26.5", code: Long = 26112605L) = ReleaseIntegrity.verify(man, apk, cert, pkg, name, code)
    check(v(m) == IntegrityStatus.VERIFIED, "matching hash and certificate verify")
    check(v(null) == IntegrityStatus.MANIFEST_MISSING, "no manifest")
    check(v(m, apk = other) == IntegrityStatus.HASH_MISMATCH, "different apk hash is rejected")
    check(v(m, cert = other) == IntegrityStatus.SIGNATURE_MISMATCH, "different certificate is rejected")
    check(v(m, apk = null) == IntegrityStatus.INVALID_APK && v(m, cert = "zz") == IntegrityStatus.INVALID_APK, "unreadable apk or certificate is INVALID APK, never verified")
    check(v(m, pkg = "com.other.app") == IntegrityStatus.IDENTITY_MISMATCH, "manifest for another package")
    check(v(m, name = "2026.11.26.4") == IntegrityStatus.IDENTITY_MISMATCH && v(m, code = 1L) == IntegrityStatus.IDENTITY_MISMATCH, "manifest for another version")
    check(v(m, apk = h.uppercase(), cert = h.uppercase()) == IntegrityStatus.VERIFIED, "digest case does not matter")
    check(IntegrityStatus.entries.count { it == IntegrityStatus.VERIFIED } == 1 && IntegrityStatus.VERIFIED.label.startsWith("VERIFIED"), "exactly one status says verified")

    // Cross-language: a manifest written by scripts/release_integrity.py (from a SIMULATED apk) must parse here.
    val fx = listOf("domain/src/test/fixtures/sample-manifest.json", "src/test/fixtures/sample-manifest.json").map(::File).firstOrNull { it.isFile }
    if (fx == null) println("  note: fixture not found from the working directory; Python-to-Kotlin manifest compatibility not checked")
    else {
        val fm = ReleaseIntegrity.parseManifest(fx.readText())
        check(fm != null && fm.publisher == PUBLISHER && fm.packageId == "com.patronhubdevs.intelligenthdr" && fm.versionCode == 26112605L, "manifest produced by the Python generator parses")
    }
    println("[release integrity] $checks checks, $failures failed")
    return failures
}
private const val PUBLISHER = "PatronHubDevs IT Services"
