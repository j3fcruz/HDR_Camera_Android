package com.patronhubdevs.intelligenthdr.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.clickable
import com.patronhubdevs.intelligenthdr.integrity.ReleaseManifest
import com.patronhubdevs.intelligenthdr.integrity.ReleaseIntegrity
import com.patronhubdevs.intelligenthdr.integrity.IntegrityStatus
import com.patronhubdevs.intelligenthdr.ApkIntegrity
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.content.ClipboardManager
import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.pm.PackageInfoCompat
import com.patronhubdevs.intelligenthdr.about.Changelog
import com.patronhubdevs.intelligenthdr.about.ChangelogEntry
import com.patronhubdevs.intelligenthdr.about.PublisherIdentity
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrFinisher
import java.util.Calendar

/** Everything on the About screen is read from the running app / device; nothing is hard-coded except the publisher identity (a fixed standard) and the bundled changelog. */
private class AboutInfo(
    val appName: String, val versionName: String, val buildNumber: String, val applicationId: String, val buildType: String,
    val androidVersion: String, val abis: String, val nativeEngine: String?,
) {
    companion object {
        fun read(ctx: Context): AboutInfo {
            val pm = ctx.packageManager
            val pi = runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull()
            val debuggable = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            // The native library may be missing on an unsupported ABI: report that honestly instead of crashing the About screen.
            val engine = runCatching { "PH-CIE native HDR engine loaded, NEON ${if (HdrFinisher.isNeonEnabled()) "on" else "off"}" }.getOrElse { "PH-CIE native HDR engine not loaded" }
            return AboutInfo(
                appName = ctx.applicationInfo.loadLabel(pm).toString(),
                versionName = pi?.versionName ?: "unknown",
                buildNumber = pi?.let { PackageInfoCompat.getLongVersionCode(it).toString() } ?: "unknown",
                applicationId = ctx.packageName,
                buildType = if (debuggable) "Debug" else "Release",
                androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                abis = Build.SUPPORTED_ABIS.joinToString(),
                nativeEngine = engine,
            )
        }
    }
}

@Composable
fun AboutDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val info = remember { AboutInfo.read(ctx) }
    val year = remember { Calendar.getInstance().get(Calendar.YEAR) }   // current year, read at display time
    var linkError by remember { mutableStateOf<String?>(null) }
    fun open(url: String) { linkError = if (openHttps(ctx, url)) null else "No browser is available to open this link." }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("About", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SectionTitle("Application")
                    InfoRow("Application", info.appName)
                    InfoRow("Version", info.versionName)
                    InfoRow("Build number", info.buildNumber)
                    InfoRow("Publisher", PublisherIdentity.NAME)
                    InfoRow("Application ID", info.applicationId)
                    InfoRow("Build type", info.buildType)

                    SectionTitle("Device")
                    InfoRow("Android version", info.androidVersion)
                    InfoRow("Supported ABIs", info.abis)

                    info.nativeEngine?.let { SectionTitle("Technology"); InfoRow("Imaging engine", it) }

                    SectionTitle("What's new in ${info.versionName}")
                    val entry = Changelog.forVersion(info.versionName)
                    if (entry == null) Text("No changelog is bundled for this version.", style = MaterialTheme.typography.bodyMedium)
                    else ChangelogSections(entry)

                    IntegritySection(info)

                    // Product website: shown only once one is assigned and verified; none is assigned for this app.
                    PublisherIdentity.PRODUCT_WEBSITE_URL?.takeIf { PublisherIdentity.isSafeHttps(it) }?.let { url ->
                        SectionTitle(PublisherIdentity.PRODUCT_WEBSITE_LABEL); LinkRow(url) { open(url) }
                    }

                    SectionTitle(PublisherIdentity.WEBSITE_LABEL)
                    Text(PublisherIdentity.NAME, style = MaterialTheme.typography.bodyMedium)
                    LinkRow(PublisherIdentity.WEBSITE_URL) { open(PublisherIdentity.WEBSITE_URL) }
                    linkError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                Text(
                    PublisherIdentity.copyright(year), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.4f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun LinkRow(url: String, onClick: () -> Unit) {
    Text(
        url, color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open $url in your browser", onClick = onClick).padding(vertical = 12.dp),
    )
}

@Composable
private fun ChangelogSections(e: ChangelogEntry) {
    @Composable fun group(title: String, items: List<String>) {
        if (items.isEmpty()) return
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        items.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp, top = 2.dp)) }
    }
    group("New features", e.newFeatures); group("Improvements", e.improvements); group("Bug fixes", e.bugFixes)
    group("Performance", e.performance); group("Security", e.security)
}

/** Opens an https link in the device's default browser. Anything that is not a plain https URL is refused; no WebView is involved. */
private fun openHttps(ctx: Context, url: String): Boolean {
    if (!PublisherIdentity.isSafeHttps(url)) return false
    return try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)); true
    } catch (_: ActivityNotFoundException) { false }
}

private const val HOW_TO_VERIFY = "1. Get the release manifest from an official PatronHubDevs release channel. Do not use a manifest that came with the APK you are checking.\n" +
    "2. Tap \"Compare with release manifest\" and choose that file. The app compares the manifest with the hash and certificate it just computed from the installed APK.\n" +
    "3. Or check on a computer: python3 scripts/release_integrity.py verify --manifest release-manifest.json --apk app-release.apk\n" +
    "4. A match shows that this install is the published build. It cannot detect a manifest that was itself tampered with, so keep the manifest on a trusted channel. Play Store installs are re-signed by Google and compare differently."

/** PatronHubDevs Release Integrity. Everything shown is computed from the installed APK; the app never claims to verify itself. */
@Composable
private fun IntegritySection(info: AboutInfo) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<ApkIntegrity.Installed?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var manifestState by remember { mutableStateOf<ReleaseManifest?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    var showHow by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { installed = withContext(Dispatchers.IO) { ApkIntegrity.read(ctx) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { ApkIntegrity.readSmallText(ctx, uri) }
            manifestState = ReleaseIntegrity.parseManifest(text); loaded = true
        }
    }
    val inst = installed; val man = manifestState
    val status: IntegrityStatus? = when {
        !loaded || inst == null -> null
        man == null -> IntegrityStatus.MANIFEST_INVALID
        else -> ReleaseIntegrity.verify(man, inst.apkSha256, inst.certSha256, info.applicationId, info.versionName, info.buildNumber.toLongOrNull() ?: -1L)
    }

    SectionTitle("PatronHubDevs Release Integrity")
    InfoRow("Publisher", PublisherIdentity.NAME)
    InfoRow("Application", info.appName)
    InfoRow("Version", info.versionName)
    InfoRow("Build number", info.buildNumber)
    InfoRow("Release date", man?.buildTimestampUtc ?: "Shown from the release manifest once you compare one")
    if (inst == null) Text("Computing checksums\u2026", style = MaterialTheme.typography.bodyMedium)
    else {
        HexRow("Installed APK SHA-256 (computed on this device)", inst.apkSha256)
        HexRow("Signing certificate SHA-256", inst.certSha256)
        if (inst.splitInstall) Text("This install is split into several APKs; only the base APK is hashed, so it will not match a single-APK manifest.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    if (info.buildType == "Debug") Text("Debug build: signed with a local debug key. This is not an official release.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

    Text("Release verification status", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    if (status == null) Text("NOT COMPARED. This app cannot vouch for itself: compare the values above with an official release manifest.", style = MaterialTheme.typography.bodyMedium)
    else Text(status.label, color = if (status == IntegrityStatus.VERIFIED) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)

    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.padding(top = 8.dp)) { Text("Compare with release manifest") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { inst?.apkSha256?.let { copy(ctx, "APK SHA-256", it); copied = "APK SHA-256 copied" } }, enabled = inst?.apkSha256 != null) { Text("Copy SHA-256", maxLines = 1, softWrap = false) }
        OutlinedButton(onClick = { inst?.certSha256?.let { copy(ctx, "Signing certificate SHA-256", it); copied = "Signing fingerprint copied" } }, enabled = inst?.certSha256 != null) { Text("Copy fingerprint", maxLines = 1, softWrap = false) }
    }
    copied?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { showInfo = !showInfo }) { Text("View release information", maxLines = 1, softWrap = false) }
        TextButton(onClick = { showHow = !showHow }) { Text("How to verify", maxLines = 1, softWrap = false) }
    }
    if (showInfo) {
        if (man == null) Text(if (loaded) "The chosen file is not a valid release manifest." else "No manifest loaded.", style = MaterialTheme.typography.bodyMedium)
        else {
            InfoRow("Manifest app", "${man.appName} (${man.packageId})"); InfoRow("Manifest version", "${man.versionName} (${man.versionCode})")
            InfoRow("Channel", man.channel); InfoRow("APK file", man.apkFile); InfoRow("Built (UTC)", man.buildTimestampUtc)
            HexRow("Manifest APK SHA-256", man.apkSha256); HexRow("Manifest signing certificate SHA-256", man.signingCertSha256)
        }
    }
    if (showHow) Text(HOW_TO_VERIFY, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun HexRow(label: String, hex: String?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hex == null) Text("Unavailable", style = MaterialTheme.typography.bodyMedium)
        else SelectionContainer { Text(ReleaseIntegrity.formatHex(hex), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun copy(ctx: Context, label: String, value: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))   // plain hex, no spaces: ready to paste into a comparison
}
