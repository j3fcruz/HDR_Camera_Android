package com.patronhubdevs.intelligenthdr.ui

import androidx.compose.material3.AlertDialog
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import android.graphics.Bitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.patronhubdevs.intelligenthdr.AppContainer
import com.patronhubdevs.intelligenthdr.ImageLoader
import com.patronhubdevs.intelligenthdr.R
import com.patronhubdevs.intelligenthdr.core.media.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun isOriginal(i: MediaItem) = i.displayName.endsWith("_original.jpg")
private fun originalOf(item: MediaItem, all: List<MediaItem>): MediaItem? = all.firstOrNull { it.displayName == item.displayName.removeSuffix(".jpg") + "_original.jpg" }

@Composable
fun GalleryScreen(c: AppContainer, onOpenStudio: () -> Unit = {}) {
    val saved by c.coordinator.savedCount.collectAsState()
    var reload by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<MediaItem?>(null) }
    val context = LocalContext.current
    var storageOk by remember { mutableStateOf(storageReady(context)) }
    val storageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { storageOk = storageReady(context) }

    LaunchedEffect(saved, reload, storageOk) {
        if (!storageOk) return@LaunchedEffect
        error = null
        items = withContext(Dispatchers.IO) {
            runCatching { c.media.listImages().filter { it.displayName.startsWith("HDR_") || it.displayName.startsWith("IMG_") } }
                .getOrElse { error = "Could not read the photo library: ${it.message}"; emptyList() }
        }
    }
    val all = items
    when {
        !storageOk -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.gallery_storage_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.gallery_storage_body), modifier = Modifier.padding(vertical = 12.dp))
            Button(onClick = { storageLauncher.launch(LEGACY_STORAGE_PERMISSIONS) }) { Text(stringResource(R.string.gallery_storage_allow)) }
            OutlinedButton(onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))) }, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.open_app_settings)) }
        }
        all == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        error != null -> EmptyState("Gallery unavailable", error ?: "")
        all.none { !isOriginal(it) } -> EmptyState("No photos yet", "HDR photos and single photos you take with this app appear here. Each HDR photo keeps its untouched original so you can compare them.")
        else -> LazyVerticalGrid(columns = GridCells.Adaptive(112.dp), contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(all.filter { !isOriginal(it) }, key = { it.uri.toString() }) { item ->
                Thumb(item, Modifier.clickable { selected = item })
            }
        }
    }
    selected?.let { item ->
        Viewer(c, item, all.orEmpty(), onEditInStudio = { selected = null; onOpenStudio() }, onClose = { selected = null }, onChanged = { selected = null; reload++ }, onNavigate = { selected = it })
    }
}

@Composable
private fun Thumb(item: MediaItem, modifier: Modifier = Modifier) {
    val resolver = LocalContext.current.contentResolver
    val bmp by produceState<Bitmap?>(null, item.uri) { value = withContext(Dispatchers.IO) { runCatching { ImageLoader.load(resolver, item.uri, 256) }.getOrNull() } }
    Box(modifier.aspectRatio(1f).background(Color.DarkGray)) {
        bmp?.let { Image(it.asImageBitmap(), item.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun Viewer(c: AppContainer, item: MediaItem, all: List<MediaItem>, onEditInStudio: () -> Unit, onClose: () -> Unit, onChanged: () -> Unit, onNavigate: (MediaItem) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = remember(item, all) { originalOf(item, all) }
    var compare by remember { mutableStateOf(false) }
    var message by remember(item) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(item) { mutableStateOf(false) }
    var opening by remember(item) { mutableStateOf(false) }
    val shots = remember(all) { all.filter { !isOriginal(it) } }
    val index = shots.indexOfFirst { it.uri == item.uri }
    val after by produceState<Bitmap?>(null, item.uri) { value = null; value = withContext(Dispatchers.IO) { runCatching { ImageLoader.load(context.contentResolver, item.uri, 2048) }.getOrNull() } }
    val before by produceState<Bitmap?>(null, original?.uri) { value = original?.let { o -> withContext(Dispatchers.IO) { runCatching { ImageLoader.load(context.contentResolver, o.uri, 2048) }.getOrNull() } } }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this photo?") },
        text = { Text(if (original != null) "The untouched original saved next to it is deleted too. This cannot be undone." else "This cannot be undone.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { c.media.delete(item.uri); original?.let { c.media.delete(it.uri) }; true } }
                    if (result.isSuccess) onChanged() else message = result.exceptionOrNull()?.message ?: "could not delete"
                }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
    )
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("Close") }
                    Text(item.displayName, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleSmall)
                    if (index >= 0) {
                        TextButton(onClick = { onNavigate(shots[index - 1]) }, enabled = index > 0) { Text("<", maxLines = 1, softWrap = false) }
                        Text("${index + 1} / ${shots.size}", style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { onNavigate(shots[index + 1]) }, enabled = index < shots.size - 1) { Text(">", maxLines = 1, softWrap = false) }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val a = after; val b = before
                    when {
                        a == null -> CircularProgressIndicator()
                        compare && b != null && a.width == b.width && a.height == b.height -> CompareSlider(b, a, Modifier.fillMaxSize())
                        else -> ZoomableImage(a, item.displayName, Modifier.fillMaxSize())
                    }
                }
                Text("${item.width}x${item.height} - ${item.sizeBytes / 1024} KB" + (message?.let { " - $it" } ?: ""), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (original != null) OutlinedButton(onClick = { compare = !compare }) { Text(if (compare) "Hide compare" else "Compare", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply { type = "image/jpeg"; putExtra(Intent.EXTRA_STREAM, item.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        context.startActivity(Intent.createChooser(send, "Share photo"))
                    }) { Text("Share", maxLines = 1, softWrap = false) }
                    Button(enabled = !opening, onClick = {
                        opening = true; message = null
                        c.coordinator.openInStudio(item.uri, item.displayName) { err -> opening = false; if (err == null) { onEditInStudio() } else { message = err } }
                    }) { Text(if (opening) "Opening..." else "Edit in Studio", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete", maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

/** Pinch to zoom, drag to pan, double-tap to toggle fit / 2.5x. Pan is clamped so the photo can never be dragged off screen, and zoom snaps back to "fit" below 1x. */
@Composable
private fun ZoomableImage(bmp: Bitmap, description: String, modifier: Modifier = Modifier) {
    var scale by remember(bmp) { mutableStateOf(1f) }
    var offset by remember(bmp) { mutableStateOf(Offset.Zero) }
    fun clamp(o: Offset, s: Float, w: Float, h: Float) = Offset(o.x.coerceIn(-(s - 1f) * w / 2f, (s - 1f) * w / 2f), o.y.coerceIn(-(s - 1f) * h / 2f, (s - 1f) * h / 2f))
    Box(modifier) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(bmp) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val s = (scale * zoom).coerceIn(1f, 8f)
                        scale = s
                        offset = clamp(offset + pan * s, s, size.width.toFloat(), size.height.toFloat())
                    }
                }
                .pointerInput(bmp) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1.05f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                    })
                }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        ) { Image(bmp.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        if (scale > 1.05f) TextButton(onClick = { scale = 1f; offset = Offset.Zero }, modifier = Modifier.align(Alignment.TopEnd)) { Text("Fit  %.1fx".format(scale), maxLines = 1, softWrap = false) }
    }
}
