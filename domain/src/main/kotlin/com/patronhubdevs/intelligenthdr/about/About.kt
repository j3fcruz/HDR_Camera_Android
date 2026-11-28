package com.patronhubdevs.intelligenthdr.about

import java.net.URI

/** PatronHubDevs Official Android About Signature v1.1: fixed publisher identity. The product website stays null until one is assigned AND verified (never invent a URL). */
object PublisherIdentity {
    const val NAME = "PatronHubDevs IT Services"
    const val WEBSITE_URL = "https://patronhubdevs.com"
    const val WEBSITE_LABEL = "Official Website"
    const val PRODUCT_WEBSITE_LABEL = "Official Product Website"
    /** No product website has been assigned to the HDR Camera, so the About screen omits the entry. */
    val PRODUCT_WEBSITE_URL: String? = null

    fun copyright(year: Int) = "© $year $NAME. All rights reserved."

    /** True only for a plain https URL with a host and no embedded credentials; everything else (http, javascript:, intent:, file:) is rejected. */
    fun isSafeHttps(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = try { URI(url) } catch (_: Exception) { return false }
        return u.scheme == "https" && !u.host.isNullOrEmpty() && u.userInfo == null
    }
}

/** What changed in ONE release. The About screen shows only the entry whose [version] equals the installed versionName. */
data class ChangelogEntry(
    val version: String,
    val newFeatures: List<String> = emptyList(), val improvements: List<String> = emptyList(), val bugFixes: List<String> = emptyList(),
    val performance: List<String> = emptyList(), val security: List<String> = emptyList(),
) {
    val isEmpty get() = newFeatures.isEmpty() && improvements.isEmpty() && bugFixes.isEmpty() && performance.isEmpty() && security.isEmpty()
}

object Changelog {
    /** Newest first. Add the entry for a release in the same change that bumps versionName in app/build.gradle.kts (a JVM check fails otherwise). */
    val entries: List<ChangelogEntry> = listOf(
        ChangelogEntry("2026.11.27.3",
            newFeatures = listOf("Edit in Studio: open any photo from the Gallery in the HDR Studio to adjust tone, noise, sharpness and colour. The original is never changed; saving creates a new photo."),
            improvements = listOf("The Studio now explains when you are editing a saved photo and starts with neutral settings so the preview matches the file.")),
        ChangelogEntry("2026.11.27.2",
            bugFixes = listOf("Fixed \"capture failed: frame is 1080x1920 but 1060x1920 was expected\": the app now trusts the size of the photo the camera actually delivers and crops the few extra pixels from the centre.")),
        ChangelogEntry("2026.11.27",
            bugFixes = listOf(
                "Fixed the \"HDR failed at capture: OutOfMemoryError\" crash with 5-frame brackets: image buffers no longer use the app's limited Java heap.",
                "The 6 MP maximum is now enforced for every photo shape (the camera could pick an 8.3 MP size).",
                "Memory is checked before the first photo; when it is low the app lowers the resolution or the bracket size and tells you.",
            ),
            newFeatures = listOf("Memory diagnostics under Settings → Device: Java heap, free RAM and the peaks of the last HDR capture.")),
        ChangelogEntry("2026.11.26.5",
            newFeatures = listOf("Release Integrity section in About: installed APK SHA-256, signing certificate SHA-256, copy buttons and a comparison against an official release manifest."),
            security = listOf("Independent release-manifest generator and APK verification utility (scripts/release_integrity.py).")),
        ChangelogEntry("2026.11.26.4",
            bugFixes = listOf("The internal build number now uses a compact scheme that passes Android lint (it was too close to the maximum allowed value).")),
        ChangelogEntry("2026.11.26.3",
            bugFixes = listOf("Photo rotation is now set with explicit values, which fixes a code-quality (lint) error in the camera module.")),
        ChangelogEntry("2026.11.26.2",
            bugFixes = listOf("Fixed a build error in the Settings screen so the app now compiles.")),
        ChangelogEntry("2026.11.26.1",
            newFeatures = listOf("Official About screen under Settings → About: app, device and build details, this changelog and the publisher website."),
            security = listOf("The Gradle distribution checksum is now pinned in the wrapper configuration.")),
        ChangelogEntry("2026.11.26",
            bugFixes = listOf("A damaged or unknown job state can no longer crash the Queue screen.", "HDR/Photo mode, front/rear camera and flash choice now survive the screen being recreated."),
            security = listOf("Backups and device-to-device transfer now exclude all app data.", "The Gradle plugin portal is limited to the Kotlin plugins.")),
        ChangelogEntry("2026.11.25.2",
            improvements = listOf("New colour theme with proper light and dark launch screens.", "Ring-style shutter button with a vibration on press.", "Readable Queue cards and a photo counter with previous/next in the viewer."),
            bugFixes = listOf("Deleting a photo now asks for confirmation; Restore defaults does too.")),
        ChangelogEntry("2026.11.25",
            newFeatures = listOf("Zoom buttons, double-tap zoom and gallery pinch-zoom.", "Photo shape: 4:3, 16:9, 1:1 or Full screen.", "Landscape layout with a side navigation rail."),
            improvements = listOf("Photos are saved upright even when the screen rotation is locked.", "An HDR capture is no longer interrupted by switching tabs or rotating.")),
    )
    fun forVersion(versionName: String?): ChangelogEntry? = entries.firstOrNull { it.version == versionName }
}
