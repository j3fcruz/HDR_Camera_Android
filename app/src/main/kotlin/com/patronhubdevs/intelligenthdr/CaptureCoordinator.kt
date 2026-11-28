package com.patronhubdevs.intelligenthdr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.patronhubdevs.intelligenthdr.camera.capture.CapturePlanner
import com.patronhubdevs.intelligenthdr.camera.capture.FloatBufferPool
import com.patronhubdevs.intelligenthdr.camera.capture.FuseResult
import com.patronhubdevs.intelligenthdr.camera.capture.HdrCaptureWorkflow
import com.patronhubdevs.intelligenthdr.camera.capture.Stage
import com.patronhubdevs.intelligenthdr.camera.x.CameraXController
import com.patronhubdevs.intelligenthdr.camera.x.CameraXFrameSource
import com.patronhubdevs.intelligenthdr.core.media.MediaStoreWriter
import com.patronhubdevs.intelligenthdr.imaging.hdr.CancelToken
import com.patronhubdevs.intelligenthdr.imaging.hdr.FinishOptions
import com.patronhubdevs.intelligenthdr.imaging.hdr.NativeBuffers
import com.patronhubdevs.intelligenthdr.processing.ProcessingQueue
import com.patronhubdevs.intelligenthdr.settings.BudgetDecision
import com.patronhubdevs.intelligenthdr.settings.DeviceBudget
import com.patronhubdevs.intelligenthdr.settings.HdrMemoryBudget
import com.patronhubdevs.intelligenthdr.settings.JobMemoryTracker
import com.patronhubdevs.intelligenthdr.settings.HdrSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

sealed interface CaptureUi {
    data object Idle : CaptureUi
    data class Working(val stage: String, val progress: Float, val summary: String, val jobId: Long) : CaptureUi
    data class Finished(val message: String) : CaptureUi
    data class Error(val message: String) : CaptureUi
}

/**
 * Orchestrates one HDR job end to end on a single background thread:
 * plan (from real camera capabilities) -> persistent queue entry -> capture N frames -> native align+fuse (cancellable)
 * -> render -> save JPEG (+ original, EXIF) to MediaStore. The fused radiance is kept for the HDR Studio.
 * Every path (success, cancel, failure, exception) restores the camera exposure, frees native buffers and finalizes the queue entry.
 */
class CaptureCoordinator(
    private val app: Context, private val settings: StateFlow<HdrSettings>, private val queue: ProcessingQueue,
    private val media: MediaStoreWriter, private val onJobsChanged: () -> Unit, private val recovered: CountDownLatch,
) {
    val ui = MutableStateFlow<CaptureUi>(CaptureUi.Idle)
    val studio = MutableStateFlow<StudioSession?>(null)
    val savedCount = MutableStateFlow(0)
    /** One-line memory summary of the last HDR job (peaks, retained frames, duration). Numbers only; also logged in debuggable builds. */
    val lastMemory = MutableStateFlow<String?>(null)
    private val activeJobs = AtomicInteger(0)
    private val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "hdr-pipeline").apply { priority = Thread.NORM_PRIORITY - 1 } }
    @Volatile private var token: CancelToken? = null
    @Volatile private var currentJob = 0L

    /**
     * The system is short of memory. When no job is running, the kept HDR Studio session (two full-size native buffers) is released: the
     * photo is already saved, only the live re-editing is lost. A running job is never touched.
     */
    fun onMemoryPressure(level: Int) {
        val critical = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (!critical) return
        synchronized(this) {
            if (ui.value is CaptureUi.Working) return
            studio.value?.let { runCatching { it.close() }; studio.value = null }
        }
    }

    fun dismissStatus() { if (ui.value !is CaptureUi.Working) ui.value = CaptureUi.Idle }

    private fun tryStart(): Boolean = synchronized(this) {
        if (ui.value is CaptureUi.Working) false else { ui.value = CaptureUi.Working("Preparing", 0f, "", 0); true }
    }

    fun cancel() {
        val id = currentJob
        if (id != 0L) { runCatching { queue.requestCancel(id) }; token?.cancel(); onJobsChanged() }
    }

    // ---- HDR capture ----

    fun captureHdr(camera: CameraXController) {
        if (!tryStart()) return
        executor.execute { runHdr(camera) }
    }

    private fun runHdr(camera: CameraXController) {
        val s = settings.value
        var jobId = 0L
        var source: CameraXFrameSource? = null
        var pool: FloatBufferPool? = null
        var session: StudioSession? = null          // once created, the session owns (and frees) the pool
        var published = false                        // true once the session lives in [studio]: then it must NOT be closed here
        var rotationLocked = false
        var tracker: JobMemoryTracker? = null
        activeJobs.incrementAndGet()
        try {
            recovered.await()                            // crash recovery of the job table must finish before a new job is queued
            studio.value?.close(); studio.value = null   // free its native memory before capturing again
            val snap = MemoryProbe.snapshot(app)
            val totalMb = (snap.systemTotalBytes shr 20).toInt()
            camera.lockCaptureRotation(); rotationLocked = true    // every frame of the bracket must have the same orientation and size
            val plan0 = CapturePlanner.plan(camera.info, camera.features, s, camera.metering(), DeviceBudget.maxFrames(totalMb, snap.lowRamDevice))
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

            val job = queue.enqueue("HDR $stamp: ${plan0.summary}", maxAttempts = 1)
            jobId = job.id
            val claimed = queue.claimNext()
            if (claimed == null || claimed.id != job.id) { queue.fail(job.id, "another job was already running", retryable = false); ui.value = CaptureUi.Error("Another job is already running"); return }
            currentJob = job.id; onJobsChanged()

            // ---- memory budget: decided BEFORE the first frame, from the real frame size and the real free memory ----
            val geometry = camera.frameGeometry()
            val (w0, h0) = geometry?.let { it.width to it.height } ?: camera.frameSize()
            val notices = ArrayList<String>()
            if (plan0.frameCount < s.bracketCount && DeviceBudget.maxFrames(totalMb, snap.lowRamDevice) < s.bracketCount)
                notices += "Bracket limited to ${plan0.frameCount} frames on this device."
            val decision = HdrMemoryBudget.decide(w0, h0, plan0.frameCount, snap)
            val go = when (decision) {
                is BudgetDecision.Reject -> { queue.fail(job.id, decision.reason, retryable = false); ui.value = CaptureUi.Error(decision.reason); return }
                is BudgetDecision.Proceed -> decision
            }
            val plan = if (go.frames == plan0.frameCount) plan0 else CapturePlanner.plan(camera.info, camera.features, s, camera.metering(), go.frames)
            go.notice?.let { notices += it }
            val w = go.width; val h = go.height
            val notice = notices.joinToString(" ").ifEmpty { null }
            tracker = JobMemoryTracker({ MemoryProbe.sample(pool?.allocatedBuffers ?: 0, activeJobs.get()) }, SystemClock::elapsedRealtime, go.estimate)
            lastMemory.value = null

            val p = FloatBufferPool(w, h, plan.frameCount + 2).also { pool = it }
            val src = CameraXFrameSource(camera, plan, w, h, geometry, w0, h0).also { source = it }
            val tok = CancelToken().also { token = it }
            val shown = if (notice == null) plan.summary else "${plan.summary}\n$notice"
            ui.value = CaptureUi.Working("Capturing ${plan.frameCount} frame(s)", 0f, shown, job.id)

            val result = HdrCaptureWorkflow(p).fuseOnly(plan.shots, src, tok, s.align.toAlignMode(), 0) { stage, f -> tracker?.sample(); report(stage, f, shown, job.id) }
            src.restoreExposure(); source = null

            when (result) {
                is FuseResult.Success -> {
                    val exif = src.baseJpeg?.let { runCatching { media.readExifTags(it.bytes, s.includeLocation) }.getOrDefault(emptyMap()) } ?: emptyMap()
                    val sess = try { StudioSession(result.fused, p, src.baseJpeg, exif, plan.summary) } catch (t: Throwable) { result.fused.close(); throw t }
                    session = sess                                    // from here the session owns the pool, even if saving fails
                    ui.value = CaptureUi.Working("Rendering and saving", 0.9f, shown, job.id)
                    tracker?.sample()
                    saveSession(sess, s.toFinishOptions(), s, stamp, includeOriginal = s.saveOriginal)
                    studio.value = sess
                    published = true                                  // the Studio owns it now and closes it when it is replaced
                    queue.complete(job.id)
                    savedCount.value = savedCount.value + 1
                    ui.value = CaptureUi.Finished("Saved HDR photo - ${plan.summary}" + (if (sess.ghostFraction > 0.02f) " (moving subjects detected and rejected)" else "") + (notice?.let { " $it" } ?: ""))
                }
                FuseResult.Cancelled -> {
                    if (queue.isCancelRequested(job.id)) queue.acknowledgeCancel(job.id) else queue.fail(job.id, "cancelled", retryable = false)
                    ui.value = CaptureUi.Finished("Cancelled")
                }
                is FuseResult.Failed -> {
                    queue.fail(job.id, "${result.stage}: ${result.message}", retryable = false)
                    ui.value = CaptureUi.Error("HDR failed at ${result.stage.name.lowercase()}: ${result.message}")
                }
            }
        } catch (t: Throwable) {
            source?.restoreExposure()
            val oom = t is OutOfMemoryError || t is NativeBuffers.OutOfNativeMemory
            val msg = if (oom) "Not enough memory to finish this HDR photo (${t.javaClass.simpleName}). Close other apps or lower the resolution or bracket size in Settings." else "Unexpected error: ${t.javaClass.simpleName}: ${t.message}"
            if (jobId != 0L) runCatching { queue.fail(jobId, msg, retryable = false) }
            ui.value = CaptureUi.Error(msg)
        } finally {
            // Deterministic release: whatever the outcome, native buffers that no session owns are freed here, not by the garbage collector.
            if (!published) { val sess = session; if (sess != null) runCatching { sess.close() } else pool?.let { runCatching { it.close() } } }
            if (rotationLocked) camera.unlockCaptureRotation()
            tracker?.let { t -> t.sample(); lastMemory.value = t.summary(); if (debuggable) Log.d("HdrMemory", t.summary()) }
            token?.close(); token = null; currentJob = 0L
            activeJobs.decrementAndGet()
            onJobsChanged()
        }
    }

    private fun report(stage: Stage, fraction: Float, summary: String, jobId: Long) {
        val text = when (stage) { Stage.CAPTURE -> "Capturing frames"; Stage.FUSE -> "Aligning and merging"; Stage.FINISH -> "Finishing"; Stage.CONFIG -> "Preparing" }
        runCatching { queue.progress(jobId, fraction) }
        ui.value = CaptureUi.Working(text, fraction, summary, jobId)
        onJobsChanged()
    }

    // ---- single photo (no HDR) ----

    fun capturePhoto(camera: CameraXController) {
        if (!tryStart()) return
        executor.execute {
            try {
                ui.value = CaptureUi.Working("Taking photo", 0.3f, "Single photo", 0)
                val jpeg = camera.takeJpeg()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val saved = media.saveImage("IMG_$stamp.jpg", "image/jpeg") { it.write(jpeg.bytes) }
                runCatching { media.applyExif(saved.uri, mapOf(ExifInterface.TAG_ORIENTATION to media.orientationFor(jpeg.rotationDegrees))) }
                savedCount.value = savedCount.value + 1
                ui.value = CaptureUi.Finished("Saved photo")
            } catch (t: Throwable) { ui.value = CaptureUi.Error("Photo failed: ${t.javaClass.simpleName}: ${t.message}") }
        }
    }

    // ---- open a saved photo in the HDR Studio ----

    /**
     * Loads the gallery photo [uri] into the HDR Studio (replacing the current Studio session). [onDone] runs on the main thread with
     * null on success or a readable error. Refused while another job is running, so memory is never doubled.
     */
    fun openInStudio(uri: Uri, displayName: String, onDone: (String?) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (!tryStart()) { main.post { onDone("Another job is running. Try again when it has finished.") }; return }
        executor.execute {
            var error: String? = null
            try {
                ui.value = CaptureUi.Working("Opening in HDR Studio", 0.3f, displayName, 0)
                studio.value?.let { runCatching { it.close() } }; studio.value = null      // free the old session's buffers first
                studio.value = StudioImport.open(app, media, uri, displayName, settings.value.includeLocation)
            } catch (t: Throwable) {
                error = when {
                    t is OutOfMemoryError || t is NativeBuffers.OutOfNativeMemory -> "Not enough memory to open this photo in the Studio. Close other apps and try again."
                    t is IllegalStateException && t.message != null -> t.message
                    else -> "Could not open this photo in the Studio (${t.javaClass.simpleName})."
                }
            } finally { ui.value = CaptureUi.Idle }
            main.post { onDone(error) }
        }
    }

    // ---- HDR Studio save ----

    fun saveFromStudio(session: StudioSession, options: FinishOptions, s: HdrSettings) {
        if (!tryStart()) return
        executor.execute {
            try {
                ui.value = CaptureUi.Working("Rendering and saving", 0.5f, "HDR Studio", 0)
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                saveSession(session, options, s, stamp + if (session.imported) "_edit" else "_studio", includeOriginal = false)
                savedCount.value = savedCount.value + 1
                ui.value = CaptureUi.Finished("Saved edited HDR photo")
            } catch (t: Throwable) { ui.value = CaptureUi.Error("Save failed: ${t.javaClass.simpleName}: ${t.message}") }
        }
    }

    private fun saveSession(session: StudioSession, options: FinishOptions, s: HdrSettings, stamp: String, includeOriginal: Boolean): Uri {
        val bmp = session.render(options)
        try {
            val saved = media.saveImage("HDR_$stamp.jpg", "image/jpeg") { out -> check(bmp.compress(Bitmap.CompressFormat.JPEG, s.jpegQuality, out)) { "JPEG encoding failed" } }
            runCatching { media.applyExif(saved.uri, session.exifTags) }
            val base = session.baseJpeg
            if (includeOriginal && base != null) {
                val orig = media.saveImage("HDR_${stamp}_original.jpg", "image/jpeg") { it.write(base.bytes) }
                runCatching { media.applyExif(orig.uri, session.exifTags + (ExifInterface.TAG_ORIENTATION to media.orientationFor(base.rotationDegrees))) }
            }
            return saved.uri
        } finally { bmp.recycle() }
    }
}
