package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.CaptureUi
import com.patronhubdevs.intelligenthdr.R
import com.patronhubdevs.intelligenthdr.camera.capture.CapturePlan
import com.patronhubdevs.intelligenthdr.camera.capture.CapturePlanner
import com.patronhubdevs.intelligenthdr.settings.CaptureRatio
import com.patronhubdevs.intelligenthdr.settings.DeviceBudget
import com.patronhubdevs.intelligenthdr.settings.ResolutionPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun Context.findActivity(): ComponentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is ComponentActivity) return c; c = c.baseContext }
    return null
}

private fun availableMb(context: Context): Long {
    val am = context.getSystemService(ActivityManager::class.java)
    return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem shr 20
}

@Composable
fun CameraScreen(c: AppContainer) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val hasCameraHardware = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }

    when {
        activity == null -> EmptyState("Camera unavailable", "The camera needs an activity context.")
        !hasCameraHardware -> EmptyState("No camera found", "This device does not report a camera. Gallery, HDR Studio and Settings still work for existing photos.")
        !granted -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Camera access needed", style = MaterialTheme.typography.titleLarge)
            Text("The camera permission is used only to show the live preview and take photos. Nothing is uploaded; this app has no network access.", modifier = Modifier.padding(vertical = 12.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            if (denied) {
                Text("Permission was denied. If Android no longer asks, open the app settings and allow the camera there.", modifier = Modifier.padding(top = 12.dp))
                OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("Open app settings") }
            }
        }
        else -> CameraContent(c, activity)
    }
}

@Composable
private fun CameraContent(c: AppContainer, activity: ComponentActivity) {
    val settings by c.settings.collectAsState()
    val ui by c.coordinator.ui.collectAsState()
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var front by rememberSaveable { mutableStateOf(false) }
    var boundTick by remember { mutableIntStateOf(0) }
    var bindError by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }
    var storageDenied by remember { mutableStateOf(false) }
    val storageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { storageDenied = !storageReady(activity) }
    var hdrMode by rememberSaveable { mutableStateOf(true) }
    var flashIndex by rememberSaveable { mutableIntStateOf(0) }
    val flashModes = remember { intArrayOf(ImageCapture.FLASH_MODE_OFF, ImageCapture.FLASH_MODE_AUTO, ImageCapture.FLASH_MODE_ON) }

    val maxFrames = remember { val am = activity.getSystemService(ActivityManager::class.java); val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }; DeviceBudget.maxFrames((mi.totalMem shr 20).toInt(), am.isLowRamDevice) }
    val resolution = remember(settings.resolution, settings.bracketCount) { DeviceBudget.fit(settings.resolution, settings.bracketCount, availableMb(activity)) ?: ResolutionPreset.FAST }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var handledRetry by remember { mutableIntStateOf(0) }
    LaunchedEffect(previewView, front, resolution, retryTick, settings.ratio, landscape) {
        val pv = previewView ?: return@LaunchedEffect
        var waited = 0
        while ((pv.width == 0 || pv.height == 0) && waited < 1000) { delay(16); waited += 16 }   // the crop geometry needs the laid-out size
        delay(120)                                                                              // let a rotation finish re-laying-out first
        while (c.coordinator.ui.value is CaptureUi.Working) delay(200)                          // never rebind under a running capture
        val force = retryTick != handledRetry; handledRetry = retryTick
        bindError = null
        c.camera.bind(activity, pv, front, resolution, settings.ratio, force) { r -> r.onSuccess { bindError = null; boundTick++ }.onFailure { bindError = it.message ?: it.javaClass.simpleName } }
    }
    var zoom by remember { mutableStateOf<Triple<Float, Float, Float>?>(null) }
    LaunchedEffect(boundTick) { while (true) { zoom = c.camera.zoomInfo(); delay(250) } }   // pinch, buttons and lens switches all show up here
    DisposableEffect(Unit) { c.cameraScreenEntered(); onDispose { c.cameraScreenLeft() } }
    // Photo rotation follows the phone's sensor, so shots are upright even with the system rotation lock on. Frozen while a capture runs (a bracket must keep one orientation).
    DisposableEffect(activity) {
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN || c.coordinator.ui.value is CaptureUi.Working) return
                c.camera.setCaptureRotation(when (degrees) { in 45..134 -> Surface.ROTATION_270; in 135..224 -> Surface.ROTATION_180; in 225..314 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 })
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    LaunchedEffect(flashIndex, boundTick) { c.camera.setFlashMode(flashModes[flashIndex]) }
    // A fresh bind starts from automatic: re-apply the saved manual controls (restored after a restart) so the preview matches the Manual tab.
    LaunchedEffect(boundTick) {
        if (boundTick == 0) return@LaunchedEffect
        val info = c.camera.info; val features = c.camera.features
        if (info != null && features != null) withContext(Dispatchers.IO) { runCatching { applyManual(c.camera, info, features, c.manual.value) } }
    }

    val plan by produceState<CapturePlan?>(initialValue = null, boundTick, settings) {
        while (true) {
            value = CapturePlanner.plan(c.camera.info, c.camera.features, settings, c.camera.metering(), maxFrames)
            delay(1500)
        }
    }
    val canSwitch = remember(boundTick) { c.camera.hasFront && c.camera.hasBack }
    val working = ui is CaptureUi.Working
    val previewDescription = stringResource(R.string.camera_preview_description)
    val shutterDescription = stringResource(if (hdrMode) R.string.shutter_hdr_description else R.string.shutter_photo_description)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
      // Landscape: the controls move to a side panel and the preview keeps the rest of the width.
      Box(if (landscape) Modifier.fillMaxSize().padding(end = 196.dp) else Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx -> PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FIT_CENTER; previewView = this } },
            modifier = Modifier.fillMaxSize().semantics { contentDescription = previewDescription },
        )
        // Touch layer above the preview: tap to focus, pinch to zoom.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { c.camera.toggleZoom() }) { o -> previewView?.let { c.camera.focusAt(it, o.x, o.y) } } }
                .pointerInput(Unit) { detectTransformGestures { _, _, zoom, _ -> c.camera.zoomBy(zoom) } }
        )

        Column(Modifier.align(Alignment.TopCenter).padding(12.dp)) {
            plan?.let { p ->
                Surface(color = Color(0xAA000000), shape = RoundedCornerShape(8.dp)) {
                    Text(if (boundTick == 0 && bindError == null) stringResource(R.string.camera_starting) else if (hdrMode) p.summary else "Single photo (no HDR)", color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                }
            }
            bindError?.let { msg ->
                Surface(color = Color(0xCC000000), shape = RoundedCornerShape(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.camera_error, msg), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { retryTick++ }) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        }

      }
        Column(
            (if (landscape) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(196.dp) else Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                .background(Color(0x99000000)).verticalScroll(rememberScrollState()).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val ratioButton: @Composable () -> Unit = {
                OutlinedButton(onClick = { c.updateSettings { it.copy(ratio = CaptureRatio.entries[(it.ratio.ordinal + 1) % CaptureRatio.entries.size]) } }, enabled = !working) {
                    Text(settings.ratio.label, color = Color.White, maxLines = 1, softWrap = false)
                }
            }
            val frontButton: @Composable () -> Unit = {
                if (canSwitch) OutlinedButton(onClick = { front = !front }, enabled = !working) { Text(if (front) "Rear" else "Front", color = Color.White, maxLines = 1, softWrap = false) }
            }
            zoom?.let { (cur, lo, hi) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { c.camera.setZoom(cur / 1.25f) }, enabled = cur > lo + 0.01f) { Text("-", color = Color.White, maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = { c.camera.setZoom(1f) }) { Text("%.1fx".format(cur), color = Color.White, maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = { c.camera.setZoom(cur * 1.25f) }, enabled = cur < hi - 0.01f) { Text("+", color = Color.White, maxLines = 1, softWrap = false) }
                }
            }
            if (landscape) {
                ChoiceRow(listOf("HDR", "Photo"), if (hdrMode) 0 else 1, enabled = !working) { hdrMode = it == 0 }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ratioButton(); frontButton() }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceRow(listOf("HDR", "Photo"), if (hdrMode) 0 else 1, enabled = !working) { hdrMode = it == 0 }
                    Box(Modifier.weight(1f))
                    ratioButton(); frontButton()
                }
            }
            if (!hdrMode && c.camera.info?.flashAvailable == true) {
                ChoiceRow(listOf("Flash off", "Auto", "On"), flashIndex, enabled = !working) { flashIndex = it }
            }
            when (val u = ui) {
                is CaptureUi.Working -> {
                    Text("${u.stage}${if (u.summary.isNotEmpty()) " - ${u.summary}" else ""}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { c.coordinator.cancel() }) { Text("Cancel", color = Color.White) }
                }
                is CaptureUi.Finished -> Row(verticalAlignment = Alignment.CenterVertically) { Text(u.message, color = Color.White, modifier = Modifier.weight(1f)); TextButton(onClick = { c.coordinator.dismissStatus() }) { Text("OK") } }
                is CaptureUi.Error -> Row(verticalAlignment = Alignment.CenterVertically) { Text(u.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f)); TextButton(onClick = { c.coordinator.dismissStatus() }) { Text("OK") } }
                CaptureUi.Idle -> Unit
            }
            if (storageDenied) {
                Text(stringResource(R.string.storage_permission_denied), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) }) { Text(stringResource(R.string.open_app_settings), color = Color.White) }
            }
            ShutterButton(hdr = hdrMode, enabled = boundTick > 0 && !working, description = shutterDescription) {
                // API 26-28 only: saving to Pictures needs the legacy storage permission; ask first, then the user taps again.
                if (!storageReady(activity)) storageLauncher.launch(LEGACY_STORAGE_PERMISSIONS)
                else if (hdrMode) c.coordinator.captureHdr(c.camera) else c.coordinator.capturePhoto(c.camera)
            }
        }
    }
}

/** Ring shutter: amber core for HDR, white for a plain photo; dimmed while busy or before the camera is ready; vibrates once on press. */
@Composable
private fun ShutterButton(hdr: Boolean, enabled: Boolean, description: String, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val ring = if (enabled) Color.White else Color(0x66FFFFFF)
    val core = when { !enabled -> Color(0x66FFFFFF); hdr -> MaterialTheme.colorScheme.primary; else -> Color.White }
    Box(
        Modifier.size(76.dp).border(4.dp, ring, CircleShape).padding(8.dp).clip(CircleShape).background(core)
            .clickable(enabled = enabled, role = Role.Button) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { if (hdr) Text("HDR", color = Color.Black, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
}
