package com.patronhubdevs.intelligenthdr.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.CaptureUi
import com.patronhubdevs.intelligenthdr.camera.x.JpegFrames
import com.patronhubdevs.intelligenthdr.settings.forImportedPhoto
import com.patronhubdevs.intelligenthdr.toFinishOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** HDR Studio: re-renders the last fused capture (kept as linear radiance) with live tone / noise / sharpness controls. */
@Composable
fun StudioScreen(c: AppContainer) {
    val session by c.coordinator.studio.collectAsState()
    val ui by c.coordinator.ui.collectAsState()
    val base by c.settings.collectAsState()
    val s = session
    if (s == null) {
        EmptyState("HDR Studio", "Take an HDR photo in the Camera tab, or open any photo from the Gallery with \"Edit in Studio\". Then adjust tone, noise and sharpness here without capturing again.")
        return
    }
    // A fresh capture starts from the Settings defaults; a saved photo starts neutral (it has already been finished once).
    val initial = remember(s) { if (s.imported) base.forImportedPhoto() else base }
    var params by remember(s) { mutableStateOf(initial) }
    var original by remember(s) { mutableStateOf<Bitmap?>(null) }
    var rendered by remember(s) { mutableStateOf<Bitmap?>(null) }
    var busy by remember(s) { mutableStateOf(true) }

    LaunchedEffect(s) { original = withContext(Dispatchers.IO) { s.baseJpeg?.let { JpegFrames.decodeUpright(it.bytes, it.rotationDegrees) } } }
    LaunchedEffect(s, params) {
        delay(250)   // debounce slider drags
        busy = true
        val bmp = withContext(Dispatchers.Default) { runCatching { s.render(params.toFinishOptions()) }.getOrNull() }
        busy = false
        if (bmp != null) rendered = bmp
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val r = rendered; val o = original
            when {
                r != null && o != null && o.width == r.width && o.height == r.height -> CompareSlider(o, r, Modifier.fillMaxSize())
                r != null -> Image(bitmap = r.asImageBitmap(), contentDescription = "HDR result", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else -> CircularProgressIndicator()
            }
            if (busy && rendered != null) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp))
        }
        Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (s.imported) Text("Editing a saved photo: it is already tone-mapped, so adjustments are gentler than on a fresh capture. The original file is never changed; saving creates a new photo.", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
            Text("${s.width}x${s.height} - ${s.planSummary}" + if (s.ghostFraction > 0.02f) " - moving subjects rejected: %.1f%%".format(s.ghostFraction * 100) else "", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            LabeledSlider("Local detail", params.toneDetail, 0.5f..3f, "%.2f".format(params.toneDetail)) { params = params.copy(toneDetail = it) }
            LabeledSlider("Shadows", params.shadowLift, 0f..1f, "%.2f".format(params.shadowLift)) { params = params.copy(shadowLift = it) }
            LabeledSlider("Highlights", params.highlightCompress, 0f..1f, "%.2f".format(params.highlightCompress)) { params = params.copy(highlightCompress = it) }
            LabeledSlider("Color saturation", params.saturation, 0f..1.5f, "%.2f".format(params.saturation)) { params = params.copy(saturation = it) }
            SwitchRow("Noise reduction", params.denoise) { params = params.copy(denoise = it) }
            LabeledSlider("Noise reduction strength", params.denoiseStrength, 0f..3f, "%.1f".format(params.denoiseStrength), enabled = params.denoise) { params = params.copy(denoiseStrength = it) }
            SwitchRow("Sharpening", params.sharpen) { params = params.copy(sharpen = it) }
            LabeledSlider("Sharpening amount", params.sharpenAmount, 0f..2f, "%.2f".format(params.sharpenAmount), enabled = params.sharpen) { params = params.copy(sharpenAmount = it) }
            SwitchRow("Extra white-balance correction", params.grayWorldWb) { params = params.copy(grayWorldWb = it) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { params = initial }) { Text("Reset") }
                Button(onClick = { c.coordinator.saveFromStudio(s, params.toFinishOptions(), params) }, enabled = ui !is CaptureUi.Working && !busy) { Text("Save as new photo") }
            }
            (ui as? CaptureUi.Working)?.let { Text(it.stage, modifier = Modifier.padding(top = 4.dp)) }
            (ui as? CaptureUi.Finished)?.let { Text(it.message, modifier = Modifier.padding(top = 4.dp)) }
            (ui as? CaptureUi.Error)?.let { Text(it.message, color = androidx.compose.material3.MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}
