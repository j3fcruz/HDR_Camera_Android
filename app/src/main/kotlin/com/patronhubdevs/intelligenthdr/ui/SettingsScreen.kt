package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.settings.AlignChoice
import com.patronhubdevs.intelligenthdr.settings.HdrSettings
import com.patronhubdevs.intelligenthdr.settings.CaptureRatio
import com.patronhubdevs.intelligenthdr.settings.ResolutionPreset

private val BRACKET_COUNTS = listOf(3, 5, 7)
private val BRACKET_STEPS = listOf(1f, 1.5f, 2f, 3f)

@Composable
fun SettingsScreen(c: AppContainer) {
    val s by c.settings.collectAsState()
    fun set(change: (HdrSettings) -> HdrSettings) = c.updateSettings(change)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)

        SectionTitle("HDR capture")
        Text("Frames per HDR photo (limited on low-memory devices)", style = MaterialTheme.typography.bodySmall)
        ChoiceRow(BRACKET_COUNTS.map { "$it" }, BRACKET_COUNTS.indexOf(s.bracketCount).coerceAtLeast(0)) { i -> set { it.copy(bracketCount = BRACKET_COUNTS[i]) } }
        Text("Exposure step between frames (EV)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        ChoiceRow(BRACKET_STEPS.map { "%.1f".format(it) }, BRACKET_STEPS.indexOf(s.bracketStepEv).let { if (it < 0) 2 else it }) { i -> set { it.copy(bracketStepEv = BRACKET_STEPS[i]) } }
        Text("Processing resolution (higher uses much more memory)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        ChoiceRow(ResolutionPreset.entries.map { it.label.substringBefore(" (") }, s.resolution.ordinal) { i -> set { it.copy(resolution = ResolutionPreset.entries[i]) } }
        Text("Photo shape (Full fills the camera screen and crops the photo to match)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        ChoiceRow(CaptureRatio.entries.map { it.label }, s.ratio.ordinal) { i -> set { it.copy(ratio = CaptureRatio.entries[i]) } }
        Text("Frame alignment", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        ChoiceRow(listOf("Off", "Shift", "Shift + rotation"), s.align.ordinal) { i -> set { it.copy(align = AlignChoice.entries[i]) } }

        SectionTitle("Output")
        SwitchRow("Keep the untouched original next to each HDR photo", s.saveOriginal) { v -> set { it.copy(saveOriginal = v) } }
        SwitchRow("Keep GPS tags if the camera already put them in the photo (this app never requests location)", s.includeLocation) { v -> set { it.copy(includeLocation = v) } }
        LabeledSlider("JPEG quality", s.jpegQuality.toFloat(), 60f..100f, "${s.jpegQuality}") { v -> set { it.copy(jpegQuality = v.toInt()) } }

        SectionTitle("Default look (adjustable per photo in HDR Studio)")
        LabeledSlider("Local detail", s.toneDetail, 0.5f..3f, "%.2f".format(s.toneDetail)) { v -> set { it.copy(toneDetail = v) } }
        LabeledSlider("Shadows", s.shadowLift, 0f..1f, "%.2f".format(s.shadowLift)) { v -> set { it.copy(shadowLift = v) } }
        LabeledSlider("Highlights", s.highlightCompress, 0f..1f, "%.2f".format(s.highlightCompress)) { v -> set { it.copy(highlightCompress = v) } }
        LabeledSlider("Color saturation", s.saturation, 0f..1.5f, "%.2f".format(s.saturation)) { v -> set { it.copy(saturation = v) } }
        SwitchRow("Noise reduction", s.denoise) { v -> set { it.copy(denoise = v) } }
        LabeledSlider("Noise reduction strength", s.denoiseStrength, 0f..3f, "%.1f".format(s.denoiseStrength), enabled = s.denoise) { v -> set { it.copy(denoiseStrength = v) } }
        SwitchRow("Sharpening", s.sharpen) { v -> set { it.copy(sharpen = v) } }
        LabeledSlider("Sharpening amount", s.sharpenAmount, 0f..2f, "%.2f".format(s.sharpenAmount), enabled = s.sharpen) { v -> set { it.copy(sharpenAmount = v) } }
        SwitchRow("Extra white-balance correction (camera already balances)", s.grayWorldWb) { v -> set { it.copy(grayWorldWb = v) } }
        var confirmReset by remember { androidx.compose.runtime.mutableStateOf(false) }
        OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Restore defaults") }
        if (confirmReset) androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Restore default settings?") }, text = { Text("All capture, processing and photo-shape settings return to their defaults. Saved photos are not affected.") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmReset = false; set { HdrSettings() } }) { Text("Restore") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )

        SectionTitle("Privacy")
        Text("This app has no network permission, needs no account and uploads nothing. Photos stay on the device (Pictures/PatronHubDevs). GPS tags are never copied unless you turn that option on, and this app never asks for or records your location.", style = MaterialTheme.typography.bodySmall)

        SectionTitle("Device compatibility")
        DeviceInfoSection()

        SectionTitle("About")
        var showAbout by remember { androidx.compose.runtime.mutableStateOf(false) }
        Text("PatronHubDevs HDR Camera", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { showAbout = true }, modifier = Modifier.padding(top = 8.dp)) { Text("About this app") }
        if (showAbout) AboutDialog(onClose = { showAbout = false })
    }
}
