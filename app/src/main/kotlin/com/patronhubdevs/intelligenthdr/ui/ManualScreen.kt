package com.patronhubdevs.intelligenthdr.ui

import android.hardware.camera2.CameraMetadata
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.ManualUi
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraInfo
import com.patronhubdevs.intelligenthdr.camera.capabilities.DeviceFeatures
import com.patronhubdevs.intelligenthdr.camera.capture.ManualMapping
import com.patronhubdevs.intelligenthdr.camera.x.CameraXController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val WB_MODES = listOf(
    "Daylight" to CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT, "Cloudy" to CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, "Shade" to CameraMetadata.CONTROL_AWB_MODE_SHADE,
    "Incandescent" to CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT, "Fluorescent" to CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT,
)

/** Pushes the UI state to the camera. Called from a background dispatcher by this screen and by the Camera screen right after every bind (so restored settings take effect at startup). */
internal fun applyManual(cam: CameraXController, info: CameraInfo, f: DeviceFeatures, m: ManualUi) {
    val exp = info.exposureTimeRangeNs; val isoR = info.isoRange
    if (m.exposureOn && f.manualExposure && exp != null && isoR != null) cam.setManualExposure(ManualMapping.shutterNs(exp, m.shutterPos), ManualMapping.iso(isoR, m.isoPos)) else cam.clearManualExposure()
    if (m.focusOn && f.manualFocus) cam.setManualFocus(ManualMapping.focusDiopters(info.minFocusDistanceDiopters, m.focusPos)) else cam.setManualFocus(null)
    cam.setManualWhiteBalance(if (m.awbMode >= 0 && m.awbMode in info.awbModes) m.awbMode else null)
    cam.setUserEvIndex(ManualMapping.clampEvIndex(m.evIndex, info.aeCompensationRange))
}

@Composable
fun ManualScreen(c: AppContainer) {
    val info = c.camera.info; val f = c.camera.features
    val m by c.manual.collectAsState()
    if (info == null || f == null) {
        EmptyState("Manual controls", "Open the Camera tab first so the app can read this camera's capabilities. Controls the camera does not support are disabled and explained here.")
        return
    }
    // Apply (debounced) whenever the state changes; keeps the live preview and HDR base exposure in sync.
    LaunchedEffect(m, info) { delay(150); withContext(Dispatchers.IO) { runCatching { applyManual(c.camera, info, f, m) } } }

    val exp = info.exposureTimeRangeNs; val isoR = info.isoRange; val evR = info.aeCompensationRange
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Camera ${info.id}: ${info.facing}, ${info.hardwareLevel}", style = MaterialTheme.typography.titleMedium)
        Text("Manual settings apply to the live preview, photos and as the base exposure of HDR brackets.", style = MaterialTheme.typography.bodySmall)

        SectionTitle("Exposure")
        if (f.manualExposure && exp != null && isoR != null) {
            SwitchRow("Manual shutter and ISO", m.exposureOn) { v -> c.updateManual { it.copy(exposureOn = v) } }
            val ns = ManualMapping.shutterNs(exp, m.shutterPos); val iso = ManualMapping.iso(isoR, m.isoPos)
            LabeledSlider("Shutter speed", m.shutterPos, 0f..1f, ManualMapping.formatShutter(ns), enabled = m.exposureOn) { v -> c.updateManual { it.copy(shutterPos = v) } }
            LabeledSlider("ISO", m.isoPos, 0f..1f, "ISO $iso", enabled = m.exposureOn) { v -> c.updateManual { it.copy(isoPos = v) } }
        } else Text("Not supported: this camera does not expose manual sensor control (needs the MANUAL_SENSOR capability). HDR brackets use exposure compensation instead.", style = MaterialTheme.typography.bodySmall)
        if (evR != null && info.aeCompensationStepEv > 0) {
            LabeledSlider("Exposure compensation", m.evIndex.toFloat(), evR.start.toFloat()..evR.endInclusive.toFloat(), "%+.1f EV".format(ManualMapping.evValue(m.evIndex, info.aeCompensationStepEv))) { v -> c.updateManual { it.copy(evIndex = v.toInt()) } }
        } else Text("Exposure compensation is not available on this camera.", style = MaterialTheme.typography.bodySmall)

        SectionTitle("Focus")
        if (f.manualFocus) {
            SwitchRow("Manual focus", m.focusOn) { v -> c.updateManual { it.copy(focusOn = v) } }
            LabeledSlider("Focus distance", m.focusPos, 0f..1f, ManualMapping.formatFocus(ManualMapping.focusDiopters(info.minFocusDistanceDiopters, m.focusPos)), enabled = m.focusOn) { v -> c.updateManual { it.copy(focusPos = v) } }
        } else Text("Not supported: this lens is fixed-focus or does not report a minimum focus distance. Tap the preview to focus automatically.", style = MaterialTheme.typography.bodySmall)

        SectionTitle("White balance")
        val offered = WB_MODES.filter { it.second in info.awbModes }
        if (offered.isNotEmpty()) {
            ChoiceRow(listOf("Auto") + offered.map { it.first }, if (m.awbMode < 0) 0 else 1 + offered.indexOfFirst { it.second == m.awbMode }.coerceAtLeast(0)) { i ->
                c.updateManual { it.copy(awbMode = if (i == 0) -1 else offered[i - 1].second) }
            }
        } else Text("This camera only offers automatic white balance.", style = MaterialTheme.typography.bodySmall)

        OutlinedButton(onClick = { c.updateManual { ManualUi() } }, modifier = Modifier.padding(top = 16.dp)) { Text("Reset everything to automatic") }
    }
}
