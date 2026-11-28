package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.patronhubdevs.intelligenthdr.DiagnosticsReport
import com.patronhubdevs.intelligenthdr.MemoryProbe
import com.patronhubdevs.intelligenthdr.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Device facts read from the hardware: ABIs, the native engine self-test (JNI), and every camera's capabilities. */
@Composable
fun DeviceInfoSection() {
    val appContext = LocalContext.current.applicationContext
    val report by produceState<DiagnosticsReport.Report?>(null) { value = withContext(Dispatchers.Default) { DiagnosticsReport.collect(appContext) } }
    val r = report
    if (r == null) { CircularProgressIndicator(); return }
    Column {
        Text("Device: ${r.device}")
        Text("Supported ABIs: ${r.abis}")
        Spacer(Modifier.height(8.dp))
        Text("Native engine (PH-CIE)", style = MaterialTheme.typography.titleSmall)
        when (val n = r.native) {
            is DiagnosticsReport.NativeStatus.Passed -> Text("PASSED in ${n.millis} ms. NEON kernels: ${n.neon}. ${n.detail}")
            is DiagnosticsReport.NativeStatus.Failed -> Text("FAILED: ${n.reason}", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(8.dp))
        Text("Memory", style = MaterialTheme.typography.titleSmall)
        val mem = remember { MemoryProbe.snapshot(appContext) }
        val lastJob by appContext.container.coordinator.lastMemory.collectAsState()
        Text("Java heap limit ${mem.javaHeapMaxBytes shr 20} MB (${mem.javaHeapUsedBytes shr 20} MB in use). RAM ${mem.systemAvailBytes shr 20} MB free of ${mem.systemTotalBytes shr 20} MB.")
        Text(lastJob?.let { "Last HDR capture: $it" } ?: "No HDR capture yet in this session.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Text("Cameras", style = MaterialTheme.typography.titleSmall)
        r.cameraError?.let { Text("Could not read camera characteristics: $it", color = MaterialTheme.colorScheme.error) }
        if (r.cameraError == null && r.cameras.isEmpty()) Text("No cameras reported by this device.")
        r.cameras.forEach { cam ->
            Spacer(Modifier.height(6.dp))
            Text(cam.title, style = MaterialTheme.typography.labelLarge)
            cam.details.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
