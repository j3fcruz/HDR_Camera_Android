package com.patronhubdevs.intelligenthdr.camera.x

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.graphics.Rect
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraCapabilityReader
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraInfo
import com.patronhubdevs.intelligenthdr.camera.capabilities.DeviceFeatures
import com.patronhubdevs.intelligenthdr.camera.capabilities.FeaturePolicy
import com.patronhubdevs.intelligenthdr.camera.capture.ManualOptionPlanner
import com.patronhubdevs.intelligenthdr.camera.capture.ManualOptionState
import com.patronhubdevs.intelligenthdr.camera.capture.Metering
import com.patronhubdevs.intelligenthdr.camera.capture.OptionAction
import com.patronhubdevs.intelligenthdr.settings.CaptureGeometry
import com.patronhubdevs.intelligenthdr.settings.CaptureRatio
import com.patronhubdevs.intelligenthdr.settings.HdrMemoryBudget
import com.patronhubdevs.intelligenthdr.settings.ResolutionPreset
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The ONLY class that talks to CameraX / Camera2 interop. Everything else in the app works on [CameraInfo], [DeviceFeatures] and
 * plain JPEG bytes, so a CameraX API change is a one-file fix. Methods that block (capture, exposure changes) must be called
 * from a background thread, never the main thread.
 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraXController(context: Context) {
    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "camerax-capture") }
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Incremented by every bind() and unbind(); a bind callback that finds a newer value is stale (screen left / re-bound) and is dropped. */
    private val bindGeneration = AtomicInteger(0)

    private var provider: ProcessCameraProvider? = null
    @Volatile private var camera: Camera? = null
    @Volatile private var imageCapture: ImageCapture? = null
    @Volatile private var latestMetering: Metering? = null

    @Volatile var info: CameraInfo? = null; private set
    @Volatile var features: DeviceFeatures? = null; private set
    @Volatile var hasFront: Boolean = false; private set
    @Volatile var hasBack: Boolean = false; private set

    // User-chosen manual state (Manual Controls screen) and the temporary state used while bracketing.
    @Volatile private var userExposure: Pair<Long, Int>? = null
    @Volatile private var bracketExposure: Pair<Long, Int>? = null
    @Volatile private var userFocusDiopters: Float? = null
    @Volatile private var userAwbMode: Int? = null
    @Volatile private var userEvIndex: Int = 0
    // What is currently bound, so a returning screen can re-attach its preview instead of tearing the camera down (e.g. while a bracket is still running).
    @Volatile private var previewUseCase: Preview? = null
    @Volatile private var boundKey: String? = null
    @Volatile private var boundOwner: LifecycleOwner? = null
    @Volatile private var captureRotation: Int = -1   // Surface.ROTATION_*; -1 = not set yet (CameraX uses the display rotation)

    /** Called from the device-orientation sensor so photos are rotated correctly even when the screen is locked to portrait. */
    @Volatile private var rotationLocked = false
    @Volatile private var pendingRotation = -1
    fun setCaptureRotation(rotation: Int) {
        // While a bracket is running every frame must have the same orientation (and therefore the same buffer size): remember the change, apply it afterwards.
        if (rotationLocked) { pendingRotation = rotation; return }
        captureRotation = rotation; imageCapture?.targetRotation = rotation
    }
    /** Called by the capture job around a bracket. [unlockCaptureRotation] applies the latest rotation that arrived in between. */
    fun lockCaptureRotation() { pendingRotation = -1; rotationLocked = true }
    fun unlockCaptureRotation() { rotationLocked = false; val r = pendingRotation; pendingRotation = -1; if (r != -1) setCaptureRotation(r) }

    fun metering(): Metering? = latestMetering
    val isBound: Boolean get() = camera != null

    /**
     * Binds preview + still capture to [owner]. [onResult] is called exactly once, on the main thread, with success or a readable failure:
     *  - a stale bind (the screen was left or a newer bind started while CameraX was initialising) is dropped without touching the camera;
     *  - a watchdog turns a CameraX provider that never answers into an error instead of a silent black screen.
     */
    fun bind(owner: LifecycleOwner, previewView: PreviewView, front: Boolean, resolution: ResolutionPreset,
             ratio: CaptureRatio = CaptureRatio.R4_3, force: Boolean = false, onResult: (Result<Unit>) -> Unit) {
        val generation = bindGeneration.incrementAndGet()
        val reported = AtomicBoolean(false)
        fun report(r: Result<Unit>) { if (reported.compareAndSet(false, true)) onResult(r) }
        val watchdog = Runnable { report(Result.failure(TimeoutException("The camera service did not respond within ${BIND_WATCHDOG_MS / 1000}s. Close other camera apps and tap Retry."))) }
        mainHandler.postDelayed(watchdog, BIND_WATCHDOG_MS)

        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            mainHandler.removeCallbacks(watchdog)
            if (generation != bindGeneration.get() || reported.get()) return@addListener   // stale: a newer bind/unbind owns the camera now
            try {
                val p = future.get(); provider = p
                hasFront = p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA); hasBack = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!p.hasCamera(selector)) { report(Result.failure(IllegalStateException(if (front) "This device has no front camera" else "This device has no back camera"))); return@addListener }

                // Geometry of the laid-out view decides the crop for the non-4:3 shapes ("Full" = exactly this view, so what you see is what you get).
                val vw = previewView.width.coerceAtLeast(1); val vh = previewView.height.coerceAtLeast(1)
                val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
                val key = "$front|${resolution.name}|${ratio.name}|${vw}x$vh|$rotation"
                previewView.scaleType = if (ratio == CaptureRatio.FULL) PreviewView.ScaleType.FILL_CENTER else PreviewView.ScaleType.FIT_CENTER
                val existing = previewUseCase
                if (!force && camera != null && existing != null && boundKey == key && boundOwner === owner) {
                    existing.surfaceProvider = previewView.surfaceProvider   // same camera session, only the on-screen view is new
                    report(Result.success(Unit)); return@addListener
                }
                val wide = CaptureGeometry.usesWideSensor(ratio, vw, vh)
                val aspect = if (wide) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                val target = if (ratio == CaptureRatio.R4_3) Size(resolution.width, resolution.height)
                             else CaptureGeometry.targetSize(resolution.megapixels, if (wide) 16 else 4, if (wide) 9 else 3).let { Size(it.first, it.second) }
                val previewBuilder = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                        val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME); val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                        if (t != null && iso != null && t > 0 && iso > 0) latestMetering = Metering(t, iso)
                    }
                })
                val preview = previewBuilder.build().also { it.surfaceProvider = previewView.surfaceProvider }
                val ic = ImageCapture.Builder()
                    .apply {
                        // One literal constant per branch: lint's WrongConstant check (and CameraX) only accept Surface.ROTATION_* values.
                        when (captureRotation) {
                            Surface.ROTATION_0 -> setTargetRotation(Surface.ROTATION_0)
                            Surface.ROTATION_90 -> setTargetRotation(Surface.ROTATION_90)
                            Surface.ROTATION_180 -> setTargetRotation(Surface.ROTATION_180)
                            Surface.ROTATION_270 -> setTargetRotation(Surface.ROTATION_270)
                            else -> Unit   // -1: not set yet, CameraX uses the display rotation
                        }
                    }
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(aspect)
                            .setResolutionStrategy(ResolutionStrategy(target, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            // The 6 MP maximum is enforced here, not hoped for: "closest higher" used to pick 3840x2160 (8.3 MP) for a 6 MP request.
                            .setResolutionFilter(ResolutionFilter { sizes, _ -> CaptureGeometry.capByPixels(sizes, HdrMemoryBudget.MAX_PIXELS) { it.width.toLong() * it.height } })
                            .build()
                    ).build()
                p.unbindAll()
                camera = null; imageCapture = null; latestMetering = null; previewUseCase = null; boundKey = null; boundOwner = null
                optionsApplied = false
                // One use-case group with a shared viewport crops the preview and the JPEG identically (only for the non-4:3 shapes; 4:3 is the unchanged full-sensor path).
                val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(ic).apply {
                    if (ratio != CaptureRatio.R4_3) {
                        val (n, d) = CaptureGeometry.viewport(ratio, vw, vh)
                        setViewPort(ViewPort.Builder(Rational(n, d), rotation).setScaleType(ViewPort.FILL_CENTER).build())
                    }
                }.build()
                val cam = p.bindToLifecycle(owner, selector, group)
                camera = cam; imageCapture = ic; previewUseCase = preview; boundKey = key; boundOwner = owner
                // Capabilities are best-effort: if they cannot be read the camera still works (the planner falls back to a single frame).
                try {
                    val id = Camera2CameraInfo.from(cam.cameraInfo).cameraId
                    val ci = CameraCapabilityReader(appContext).read(id)
                    info = ci; features = FeaturePolicy.decide(ci)
                } catch (_: Throwable) { info = null; features = null }
                // NEVER wait on a camera future in this callback: it runs on the MAIN thread, which CameraX needs in order to start
                // the camera, so waiting deadlocks until the timeout (seen on a real phone: "Waited 4 seconds ... clearCaptureRequestOptions").
                runCatching { applyManualOptions(wait = false) }
                runCatching { cam.cameraControl.setExposureCompensationIndex(userEvIndex) }
                report(Result.success(Unit))
            } catch (t: Throwable) {
                report(Result.failure(t))
            }
        }, mainExecutor)
    }

    /** Safe from any thread: CameraX must be unbound on the main thread, so a background caller is posted there. */
    fun unbind() {
        bindGeneration.incrementAndGet()
        val release = Runnable { provider?.unbindAll(); camera = null; imageCapture = null; latestMetering = null; previewUseCase = null; boundKey = null; boundOwner = null }
        if (onMainThread()) release.run() else mainHandler.post(release)
    }

    // ---- capture (blocking; background thread only) ----

    fun takeJpeg(timeoutMs: Long = 20_000): CapturedJpeg {
        val ic = imageCapture ?: error("camera is not bound")
        check(Looper.myLooper() != Looper.getMainLooper()) { "takeJpeg must not run on the main thread" }
        val latch = CountDownLatch(1)
        val ok = AtomicReference<CapturedJpeg?>(null); val err = AtomicReference<Throwable?>(null)
        ic.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                    ok.set(CapturedJpeg(bytes, image.imageInfo.rotationDegrees, image.width, image.height))
                } catch (t: Throwable) { err.set(t) } finally { image.close(); latch.countDown() }
            }
            override fun onError(exception: ImageCaptureException) { err.set(exception); latch.countDown() }
        })
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw TimeoutException("camera did not deliver a photo within ${timeoutMs / 1000}s")
        err.get()?.let { throw it }
        return ok.get() ?: error("camera returned no image")
    }

    /**
     * What the next capture will deliver. [crop] is the view-port crop in the stream's own (unrotated) pixels, or null for the full stream.
     * CameraX versions differ in whether they crop the JPEG themselves, so [CameraXFrameSource] accepts either a cropped JPEG
     * (header size == crop size) or the full stream (header size == [fullWidth] x [fullHeight]) and crops it itself.
     */
    class FrameGeometry(val width: Int, val height: Int, val crop: Rect?, val fullWidth: Int, val fullHeight: Int, val rotationDegrees: Int)

    /** Geometry of the next capture from the bound use case (no capture is taken); null when it is not known yet. */
    fun frameGeometry(): FrameGeometry? {
        val r = imageCapture?.resolutionInfo ?: return null
        val s = r.resolution; val c = r.cropRect
        val hasCrop = c.width() > 0 && c.height() > 0 && (c.width() != s.width || c.height() != s.height)
        val cw = if (hasCrop) c.width() else s.width; val ch = if (hasCrop) c.height() else s.height
        val swap = ((r.rotationDegrees % 180) + 180) % 180 == 90
        return FrameGeometry(if (swap) ch else cw, if (swap) cw else ch, if (hasCrop) Rect(c) else null, s.width, s.height, r.rotationDegrees)
    }

    /** Upright output size of the next capture, from the bound use case; falls back to one probe capture. */
    fun frameSize(): Pair<Int, Int> {
        frameGeometry()?.let { return it.width to it.height }
        val j = takeJpeg()
        return JpegFrames.uprightSize(j.bytes, j.rotationDegrees) ?: error("could not determine frame size")
    }

    // ---- exposure control ----

    private fun onMainThread() = Looper.myLooper() == Looper.getMainLooper()

    /** Temporary exact exposure for one bracket frame (manual-sensor plans). Background thread: waits until the camera accepted it. */
    fun setBracketExposure(timeNs: Long, iso: Int) { bracketExposure = timeNs to iso; applyManualOptions(wait = true) }
    fun clearBracketExposure() { bracketExposure = null; applyManualOptions(wait = true); setEvIndex(userEvIndex) }

    /** Exposure compensation. Never blocks the main thread; a slow acknowledgement is tolerated (the caller's settle delay covers it). */
    fun setEvIndex(index: Int) {
        val future = camera?.cameraControl?.setExposureCompensationIndex(index) ?: return
        if (onMainThread()) return
        awaitQuietly(future, 6)
    }

    /**
     * Waits (background thread only) for a camera control future, but never fails the caller because of it. These futures complete when the
     * request reaches the camera; they time out while the session is (re)configuring and fail with a cancellation when a use case is rebound.
     * In both cases the option is still applied by the camera, and the callers already wait a settle delay before capturing.
     */
    private fun awaitQuietly(future: java.util.concurrent.Future<*>, seconds: Long) {
        try { future.get(seconds, TimeUnit.SECONDS) }
        catch (_: TimeoutException) { /* applied asynchronously */ }
        catch (_: CancellationException) { /* superseded by a newer request or a rebind */ }
        catch (_: ExecutionException) { /* camera closed / rebinding: the next bind re-applies the options */ }
        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    // ---- Manual Controls screen (fire-and-forget: the preview picks the options up on the next request) ----

    fun setManualExposure(timeNs: Long, iso: Int) { userExposure = timeNs to iso; applyManualOptions(wait = false) }
    fun clearManualExposure() { userExposure = null; applyManualOptions(wait = false) }
    fun setManualFocus(diopters: Float?) { userFocusDiopters = diopters; applyManualOptions(wait = false) }
    fun setManualWhiteBalance(awbMode: Int?) { userAwbMode = awbMode; applyManualOptions(wait = false) }
    fun setUserEvIndex(index: Int) { userEvIndex = index; runCatching { camera?.cameraControl?.setExposureCompensationIndex(index) } }
    val currentUserEvIndex: Int get() = userEvIndex

    @Volatile private var optionsApplied = false
    private companion object { const val BIND_WATCHDOG_MS = 12_000L }

    private fun applyManualOptions(wait: Boolean) {
        val cam = camera ?: return
        val state = ManualOptionState(ManualOptionPlanner.effectiveExposure(userExposure, bracketExposure), userFocusDiopters, userAwbMode)
        val control = Camera2CameraControl.from(cam.cameraControl)
        val future = when (val action = ManualOptionPlanner.decide(state, optionsApplied)) {
            OptionAction.None -> return                       // all-automatic and nothing applied: send nothing
            OptionAction.Clear -> { optionsApplied = false; control.clearCaptureRequestOptions() }
            is OptionAction.Set -> { optionsApplied = true; control.setCaptureRequestOptions(buildOptions(action.state)) }
        }
        if (wait && !onMainThread()) awaitQuietly(future, 4)   // never block the UI thread; never fail a capture because the acknowledgement was slow
    }

    private fun buildOptions(s: ManualOptionState): CaptureRequestOptions {
        val b = CaptureRequestOptions.Builder()
        s.exposure?.let { (timeNs, iso) ->
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, timeNs)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
        }
        s.focusDiopters?.let {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        s.awbMode?.let { b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it) }
        return b.build()
    }

    // ---- viewfinder helpers (main thread) ----

    fun zoomBy(factor: Float) {
        val cam = camera ?: return
        val z = cam.cameraInfo.zoomState.value ?: return
        cam.cameraControl.setZoomRatio((z.zoomRatio * factor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
    }
    /** Current / min / max zoom ratio, or null while no camera is bound. */
    fun zoomInfo(): Triple<Float, Float, Float>? { val z = camera?.cameraInfo?.zoomState?.value ?: return null; return Triple(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio) }
    /** Absolute zoom, clamped to what the lens supports. */
    fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val z = cam.cameraInfo.zoomState.value ?: return
        cam.cameraControl.setZoomRatio(ratio.coerceIn(z.minZoomRatio, z.maxZoomRatio))
    }
    /** Double-tap behaviour: back to 1x when zoomed in, otherwise 2x (both clamped to the lens range). */
    fun toggleZoom() { val z = zoomInfo() ?: return; setZoom(if (z.first > 1.05f) 1f else 2f) }
    fun focusAt(previewView: PreviewView, x: Float, y: Float) {
        val cam = camera ?: return
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(previewView.meteringPointFactory.createPoint(x, y)).build())
    }
    fun setFlashMode(mode: Int) { imageCapture?.flashMode = mode }
}
