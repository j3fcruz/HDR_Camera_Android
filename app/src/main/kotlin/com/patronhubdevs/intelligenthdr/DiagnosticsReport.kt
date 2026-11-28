package com.patronhubdevs.intelligenthdr

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraCapabilityReader
import com.patronhubdevs.intelligenthdr.camera.capabilities.FeaturePolicy
import com.patronhubdevs.intelligenthdr.imaging.hdr.AlignMode
import com.patronhubdevs.intelligenthdr.imaging.hdr.FinishOptions
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrEngine
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrFinisher
import com.patronhubdevs.intelligenthdr.imaging.hdr.HdrResult
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

/** Collects the facts shown by the Device Compatibility screen. Everything is read from the device; nothing is assumed. */
object DiagnosticsReport {
    data class CameraLine(val id: String, val title: String, val details: List<String>)
    sealed interface NativeStatus {
        data class Passed(val neon: Boolean, val millis: Long, val detail: String) : NativeStatus
        data class Failed(val reason: String) : NativeStatus
    }
    data class Report(val device: String, val abis: String, val native: NativeStatus, val cameras: List<CameraLine>, val cameraError: String?)

    fun collect(context: Context): Report {
        var cameraError: String? = null
        val cameras = try {
            CameraCapabilityReader(context).readAll().map { info ->
                val f = FeaturePolicy.decide(info)
                CameraLine(
                    info.id, "Camera ${info.id}: ${info.facing} (${info.hardwareLevel})",
                    listOf(
                        "HDR bracketing: ${f.bracketingMode}" + if (f.maxEvCompensation > 0) " (AE compensation up to ±%.1f EV)".format(f.maxEvCompensation) else "",
                        "Manual ISO/shutter: ${f.manualExposure}   Manual focus: ${f.manualFocus}   Manual WB: ${f.manualWhiteBalance}",
                        "RAW capture: ${f.rawCapture}   Burst: ${f.burstCapture}   10-bit HDR video: ${f.tenBitHdrVideo}   Flash: ${f.flash}",
                        "Largest JPEG: ${f.maxJpeg?.let { "%dx%d (%.1f MP)".format(it.width, it.height, it.megapixels) } ?: "none reported"}",
                        "Max digital zoom: %.1fx   Physical cameras: ${info.physicalCameraIds.size}".format(info.maxDigitalZoom),
                    ),
                )
            }
        } catch (t: Throwable) { cameraError = "${t.javaClass.simpleName}: ${t.message}"; emptyList() }
        return Report("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", Build.SUPPORTED_ABIS.joinToString(), nativeSelfTest(), cameras, cameraError)
    }

    private fun srgb(v: Float): Float { val c = v.coerceIn(0f, 1f); return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f }

    /** Fuses three synthetic exposures with the real native engine, then runs the in-place finishing pass, and checks the numbers. */
    private fun nativeSelfTest(): NativeStatus {
        try {
        val t0 = SystemClock.elapsedRealtime()
        val w = 96; val h = 64
        val exposures = floatArrayOf(4f, 1f, 0.25f)
        val frames = exposures.map { e ->
            HdrEngine.allocateFloats(w * h * 3).also { b ->
                for (y in 0 until h) for (x in 0 until w) {
                    val radiance = 0.02f + 0.5f * x / (w - 1) + 0.05f * ((x / 4 + y / 4) % 2)  // gradient + checker for alignment
                    for (c in 0..2) b.putFloat(((y * w + x) * 3 + c) * 4, round(255f * srgb(min(radiance * e, 1f))) / 255f)
                }
            }
        }
        val out = HdrEngine.allocateFloats(w * h * 3)
        when (val r = HdrEngine.fuse(frames, exposures, floatArrayOf(100f, 100f, 100f), w, h, AlignMode.Similarity, 0, 32, null, out, null)) {
            is HdrResult.Ok -> Unit
            else -> return NativeStatus.Failed("fuse returned $r")
        }
        val cx = w / 2; val cy = h / 2
        val expected = 0.02f + 0.5f * cx / (w - 1) + 0.05f * ((cx / 4 + cy / 4) % 2)
        val got = out.getFloat(((cy * w + cx) * 3 + 1) * 4)
        val relErr = abs(got - expected) / expected
        if (!(relErr < 0.05f)) return NativeStatus.Failed("fused radiance %.4f differs from expected %.4f by %.1f%%".format(got, expected, relErr * 100))
        when (val r = HdrFinisher.finish(out, w, h, FinishOptions(denoise = false), out)) {  // fully in place
            is HdrResult.Ok -> Unit
            else -> return NativeStatus.Failed("finish returned $r")
        }
        for (i in 0 until w * h * 3) { val v = out.getFloat(i * 4); if (!(v in 0f..1f)) return NativeStatus.Failed("finished pixel out of range: $v") }
        return NativeStatus.Passed(HdrFinisher.isNeonEnabled(), SystemClock.elapsedRealtime() - t0, "fusion error %.2f%% at centre; finished image in [0,1]".format(relErr * 100))
        } catch (t: Throwable) { return NativeStatus.Failed("${t.javaClass.simpleName}: ${t.message}") }
    }
}
