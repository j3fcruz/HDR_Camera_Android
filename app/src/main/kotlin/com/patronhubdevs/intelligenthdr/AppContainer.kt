package com.patronhubdevs.intelligenthdr

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import android.app.Application
import android.content.Context
import com.patronhubdevs.intelligenthdr.camera.x.CameraXController
import com.patronhubdevs.intelligenthdr.core.data.SettingsStore
import com.patronhubdevs.intelligenthdr.core.data.SqliteJobStore
import com.patronhubdevs.intelligenthdr.core.media.MediaStoreWriter
import com.patronhubdevs.intelligenthdr.processing.Clock
import com.patronhubdevs.intelligenthdr.processing.ProcessingJob
import com.patronhubdevs.intelligenthdr.processing.ProcessingQueue
import com.patronhubdevs.intelligenthdr.settings.HdrSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch

/** Manual Controls UI state. Slider positions are 0..1 (mapped to real ranges from the camera's characteristics when applied). */
data class ManualUi(
    val exposureOn: Boolean = false, val shutterPos: Float = 0.45f, val isoPos: Float = 0.15f,
    val focusOn: Boolean = false, val focusPos: Float = 0f,
    val awbMode: Int = -1,            // -1 = automatic; otherwise a CONTROL_AWB_MODE_* value
    val evIndex: Int = 0,
)

/** Hand-wired singletons (no DI framework). Lives as long as the process, so state survives configuration changes. */
class AppContainer(app: Application) {
    private val settingsStore = SettingsStore(app)
    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<HdrSettings> = _settings

    fun updateSettings(change: (HdrSettings) -> HdrSettings) {
        val next = change(_settings.value).validated()
        _settings.value = next
        settingsStore.save(next)
    }

    val jobStore = SqliteJobStore(app)
    val queue = ProcessingQueue(jobStore, Clock { System.currentTimeMillis() })
    private val _jobs = MutableStateFlow<List<ProcessingJob>>(emptyList())
    val jobs: StateFlow<List<ProcessingJob>> = _jobs
    fun refreshJobs() { _jobs.value = jobStore.all().sortedByDescending { it.createdMs } }

    // Manual controls survive process death (small SharedPreferences file); values are re-validated against the camera's ranges when applied.
    private val manualPrefs = app.getSharedPreferences("manual_state", Context.MODE_PRIVATE)
    private val _manual = MutableStateFlow(loadManual())
    val manual: StateFlow<ManualUi> = _manual
    fun updateManual(change: (ManualUi) -> ManualUi) { val next = change(_manual.value); _manual.value = next; saveManual(next) }
    private fun loadManual(): ManualUi {
        val d = ManualUi()
        return ManualUi(
            exposureOn = manualPrefs.getBoolean("exposureOn", d.exposureOn), shutterPos = manualPrefs.getFloat("shutterPos", d.shutterPos).coerceIn(0f, 1f),
            isoPos = manualPrefs.getFloat("isoPos", d.isoPos).coerceIn(0f, 1f), focusOn = manualPrefs.getBoolean("focusOn", d.focusOn),
            focusPos = manualPrefs.getFloat("focusPos", d.focusPos).coerceIn(0f, 1f), awbMode = manualPrefs.getInt("awbMode", d.awbMode), evIndex = manualPrefs.getInt("evIndex", d.evIndex),
        )
    }
    private fun saveManual(m: ManualUi) {
        manualPrefs.edit().putBoolean("exposureOn", m.exposureOn).putFloat("shutterPos", m.shutterPos).putFloat("isoPos", m.isoPos).putBoolean("focusOn", m.focusOn)
            .putFloat("focusPos", m.focusPos).putInt("awbMode", m.awbMode).putInt("evIndex", m.evIndex).apply()
    }

    val media = MediaStoreWriter(app.contentResolver)
    val camera = CameraXController(app)
    @Volatile private var cameraVisible = false
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var releaseJob: Job? = null
    fun cameraScreenEntered() { cameraVisible = true; releaseJob?.cancel(); releaseJob = null }
    /**
     * The Camera tab left the screen (tab switch, screen change). The camera is released now, unless an HDR bracket is still being captured:
     * then it stays bound until the capture finishes (unbinding mid-bracket would fail the photo) and is released afterwards if the tab is still not showing.
     */
    fun cameraScreenLeft() {
        cameraVisible = false
        if (coordinator.ui.value !is CaptureUi.Working) { camera.unbind(); return }
        releaseJob?.cancel()
        releaseJob = appScope.launch {
            // Wait (at most 5 minutes) for the running capture to finish, then release unless the user came back to the Camera tab.
            withTimeoutOrNull(5 * 60_000L) { coordinator.ui.first { it !is CaptureUi.Working } }
            if (!cameraVisible) camera.unbind()
        }
    }

    /** Released when crash recovery of the job table has finished; HDR jobs wait for it so recovery can never mark a brand-new job as interrupted. */
    private val recovered = CountDownLatch(1)
    val coordinator = CaptureCoordinator(app, settings, queue, media, ::refreshJobs, recovered)

    init {
        // A job still RUNNING at process start was killed mid-flight; its frames are gone, so it is marked failed (maxAttempts = 1).
        // Runs off the main thread so Application.onCreate does no database I/O (startup / ANR risk); HDR jobs await [recovered].
        Thread({
            try { runCatching { queue.recoverAfterRestart(); refreshJobs() } } finally { recovered.countDown() }
        }, "hdr-init").start()
    }
}

class HdrApp : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() { super.onCreate(); container = AppContainer(this) }
    /** Frees the HDR Studio's native buffers when the system is short of memory (never while a job runs). */
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (::container.isInitialized) container.coordinator.onMemoryPressure(level) }
}

val Context.container: AppContainer get() = (applicationContext as HdrApp).container
