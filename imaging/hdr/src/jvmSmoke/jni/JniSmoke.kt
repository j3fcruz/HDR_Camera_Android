package com.patronhubdevs.intelligenthdr.imaging.hdr

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.system.exitProcess

// Executes the REAL native library through the REAL Kotlin bridge on a JVM. Run with -Djava.library.path=<dir of libphcie_jni.so>.
private var failures = 0
private var checks = 0
private fun check(cond: Boolean, msg: String) { checks++; if (!cond) { failures++; println("  FAIL: $msg") } }

private fun hash01(x: Int, y: Int): Float {
    var h = x * 374761393 + y * 668265263
    h = (h xor (h ushr 13)) * 1274126177; h = h xor (h ushr 16)
    return (h and 0xffff) / 65535f
}
private fun lin2srgb(v: Float): Float { val c = v.coerceIn(0f, 1f); return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f }
private fun radiance(x: Int, y: Int, w: Int, c: Int): Float {
    val cast = floatArrayOf(1f, 0.8f, 0.6f)
    return 0.01f * 10f.pow(3f * x / (w - 1)) * (0.7f + 0.6f * hash01(x / 3, y / 3)) * cast[c]
}
private fun capture(w: Int, h: Int, e: Float): ByteBuffer {
    val b = HdrEngine.allocateFloats(w * h * 3)
    for (y in 0 until h) for (x in 0 until w) for (c in 0..2)
        b.putFloat(round(255f * lin2srgb(min(radiance(x, y, w, c) * e, 1f))) / 255f)
    b.rewind(); return b
}

fun main() {
    val w = 160; val h = 120
    println("[JNI smoke] loading libphcie_jni via System.loadLibrary, java ${System.getProperty("java.version")}")
    val ev = floatArrayOf(8f, 1f, 0.05f)
    val frames = ev.map { capture(w, h, it) }
    val out = HdrEngine.allocateFloats(w * h * 3); val mask = HdrEngine.allocateFloats(w * h)

    val r = HdrEngine.fuse(frames, ev, floatArrayOf(100f, 100f, 100f), w, h, AlignMode.Similarity, 2, 16, null, out, mask)
    check(r is HdrResult.Ok, "fuse via JNI returned $r")
    val errs = ArrayList<Double>()
    for (y in 0 until h) for (x in 0 until w) for (c in 0..2) {
        val got = out.getFloat(((y * w + x) * 3 + c) * 4); val want = radiance(x, y, w, c)
        errs.add(abs(got - want) / want.toDouble())
    }
    errs.sort(); val med = errs[errs.size / 2]; val p95 = errs[(errs.size * 0.95).toInt()]
    println("  fuse via JNI: median rel err %.4f, p95 %.4f, ghost fraction %s".format(med, p95, (r as? HdrResult.Ok)?.ghostFraction))
    check(med < 0.02 && p95 < 0.10, "HDR recovery through JNI out of tolerance (median $med p95 $p95)")
    check((r as? HdrResult.Ok)?.ghostFraction?.let { it < 0.01f } == true, "false ghosts on a static scene")

    // The same call through the raw C++ numbers must be reproducible run-to-run.
    val out2 = HdrEngine.allocateFloats(w * h * 3)
    HdrEngine.fuse(frames, ev, floatArrayOf(100f, 100f, 100f), w, h, AlignMode.Similarity, 1, 7, null, out2, null)
    check(out == out2, "result independent of thread count / tile size across JNI")

    // Cancellation
    CancelToken().use { tok ->
        tok.cancel()
        check(HdrEngine.fuse(frames, ev, floatArrayOf(100f, 100f, 100f), w, h, cancel = tok, out = HdrEngine.allocateFloats(w * h * 3)) is HdrResult.Cancelled, "cancelled token must yield Cancelled")
    }

    // Argument validation across the JNI boundary
    check(HdrEngine.fuse(frames, ev, floatArrayOf(100f, 100f, 100f), w, h, out = HdrEngine.allocateFloats(16)) is HdrResult.Failed, "undersized output buffer must fail, not overrun")
    var threw = false
    try { HdrEngine.fuse(listOf(ByteBuffer.allocate(w * h * 12)), floatArrayOf(1f), floatArrayOf(100f), w, h, out = out) } catch (e: IllegalArgumentException) { threw = true }
    check(threw, "non-direct buffer must be rejected before reaching native code")
    check(HdrEngine.fuse(frames, floatArrayOf(8f, 0f, 0.05f), floatArrayOf(100f, 100f, 100f), w, h, out = HdrEngine.allocateFloats(w * h * 3)) is HdrResult.Failed, "zero exposure must fail")

    // Finishing pipeline through HdrFinisher
    val fin = HdrEngine.allocateFloats(w * h * 3)
    val fr = HdrFinisher.finish(out, w, h, FinishOptions(noiseA = 0.003f), fin)
    check(fr is HdrResult.Ok, "finish via JNI returned $fr")
    var okRange = true; var mr = 0.0; var mg = 0.0; var mb = 0.0
    for (i in 0 until w * h) { val r0 = fin.getFloat(i * 12); val g0 = fin.getFloat(i * 12 + 4); val b0 = fin.getFloat(i * 12 + 8)
        okRange = okRange && r0 in 0f..1f && g0 in 0f..1f && b0 in 0f..1f && r0.isFinite(); mr += r0; mg += g0; mb += b0 }
    println("  finish via JNI: mean r/g %.4f b/g %.4f (input cast r=1.0 g=0.8 b=0.6); neon=%s".format(mr / mg, mb / mg, HdrFinisher.isNeonEnabled()))
    check(okRange, "finish output must be finite and in [0,1]")
    check(abs(mr / mg - 1.0) < 0.03 && abs(mb / mg - 1.0) < 0.03, "white balance removed the cast through JNI")
    check(HdrFinisher.finish(out, w, h, FinishOptions(sharpenRadius = 0), fin) is HdrResult.Failed, "invalid sharpen radius surfaces as Failed")

    // Fully in-place finish through JNI: the SAME direct buffer is input and output (the low-memory path).
    val inplace = HdrEngine.allocateFloats(w * h * 3)
    for (i in 0 until w * h * 3) inplace.putFloat(i * 4, out.getFloat(i * 4))
    val ip = HdrFinisher.finish(inplace, w, h, FinishOptions(noiseA = 0.003f), inplace)
    var same = ip is HdrResult.Ok
    for (i in 0 until w * h * 3) if (inplace.getFloat(i * 4) != fin.getFloat(i * 4)) { same = false; break }
    check(same, "in-place finish (output buffer == input buffer) must equal the out-of-place result exactly")

    // Tonemap entry point + native cancel handle lifecycle
    val tm = HdrEngine.allocateFloats(w * h * 3)
    check(NativeHdr.nativeTonemap(out, w, h, tm) == 0, "nativeTonemap")
    val hnd = NativeHdr.nativeCancelCreate(); check(hnd != 0L, "cancel handle"); NativeHdr.nativeCancelSet(hnd); NativeHdr.nativeCancelDestroy(hnd)

    println("[JNI smoke] $checks checks, $failures failed")
    exitProcess(if (failures == 0) 0 else 1)
}
