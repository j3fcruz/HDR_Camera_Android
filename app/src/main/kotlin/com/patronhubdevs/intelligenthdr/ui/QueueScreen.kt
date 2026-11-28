package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.processing.JobState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Persistent job history (SQLite, survives restarts) with live progress and cancellation of the running job. */
@Composable
fun QueueScreen(c: AppContainer) {
    val jobs by c.jobs.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { c.refreshJobs() } }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Processing queue", style = MaterialTheme.typography.titleLarge)
            OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { c.jobStore.deleteTerminal(); c.refreshJobs() } }, enabled = jobs.any { it.state.terminal }) { Text("Clear finished") }
        }
        if (jobs.isEmpty()) EmptyState("Nothing queued", "Each HDR capture is recorded here with its progress, result or error. A job interrupted by the app being killed is marked failed on the next start.")
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            items(jobs, key = { it.id }) { job ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val stateColor = when (job.state) { JobState.FAILED -> MaterialTheme.colorScheme.error; JobState.SUCCEEDED -> MaterialTheme.colorScheme.secondary; else -> MaterialTheme.colorScheme.primary }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("HDR capture", style = MaterialTheme.typography.titleSmall)
                            Text(job.state.name.lowercase().replaceFirstChar { it.uppercase() }, color = stateColor, style = MaterialTheme.typography.labelLarge)
                        }
                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(job.createdMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (job.state == JobState.RUNNING) {
                            LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
                            Text(if (job.cancelRequested) "Cancelling..." else "%.0f%%".format(job.progress * 100), style = MaterialTheme.typography.bodySmall)
                        }
                        job.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (!job.state.terminal && !job.cancelRequested) {
                            OutlinedButton(onClick = {
                                scope.launch(Dispatchers.IO) { if (job.state == JobState.RUNNING) c.coordinator.cancel() else c.queue.requestCancel(job.id); c.refreshJobs() }
                            }) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }
}
