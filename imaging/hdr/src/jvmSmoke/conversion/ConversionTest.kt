package com.patronhubdevs.intelligenthdr.imaging.hdr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.system.exitProcess

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }
private fun buf(pixels: Int) = ByteBuffer.allocateDirect(pixels * 12).order(ByteOrder.nativeOrder())

fun main() {
    println("[image conversion]")
    // every 8-bit level of every channel survives ARGB -> float -> ARGB exactly
    val n = 256 * 3 + 5
    val src = IntArray(n) { i -> val v = i % 256; (0xFF shl 24) or (v shl 16) or (((v + 85) % 256) shl 8) or ((v + 170) % 256) }
    val b = buf(n); ImageConversion.argbToFloatRgb(src, n, b)
    val back = IntArray(n); ImageConversion.floatRgbToArgb(b, n, back)
    check(back.contentEquals(src), "ARGB -> float -> ARGB round trip is exact for all channel levels")
    check(b.getFloat(0) == ((src[0] shr 16) and 255) / 255f && b.getFloat(4) == ((src[0] shr 8) and 255) / 255f, "float values are level/255, R then G then B")
    // sRGB -> linear (used when a saved photo is opened in the Studio)
    val lin = IntArray(4) { (0xFF shl 24) or (listOf(0, 10, 128, 255)[it] shl 16) or (listOf(0, 10, 128, 255)[it] shl 8) or listOf(0, 10, 128, 255)[it] }
    val lb = buf(4); ImageConversion.argbToLinearRgb(lin, 4, lb)
    check(lb.getFloat(0) == 0f && lb.getFloat(36) == 1f, "linear: level 0 -> 0, level 255 -> 1")
    check(Math.abs(lb.getFloat(12) - 10f / 255f / 12.92f) < 1e-7f, "linear: dark levels use the linear segment (10 -> ${lb.getFloat(12)})")
    check(Math.abs(lb.getFloat(24) - 0.21586f) < 1e-4f, "linear: level 128 -> 0.2159 (${lb.getFloat(24)})")
    check((0 until 255).all { ImageConversion.srgbLevelToLinear(it) < ImageConversion.srgbLevelToLinear(it + 1) }, "linear table is strictly increasing")
    // spans multiple internal chunks (4096 px) and the tail
    val big = 4096 * 2 + 77; val bigSrc = IntArray(big) { it * 2654435761L.toInt() or (0xFF shl 24) }
    val bb = buf(big); ImageConversion.argbToFloatRgb(bigSrc, big, bb); val bigBack = IntArray(big); ImageConversion.floatRgbToArgb(bb, big, bigBack)
    check(bigBack.contentEquals(IntArray(big) { bigSrc[it] or (0xFF shl 24) }), "multi-chunk buffer round trip (alpha is normalised to opaque)")
    // clamping / NaN / rounding
    val odd = buf(3); odd.putFloat(0, -0.5f); odd.putFloat(4, 1.5f); odd.putFloat(8, Float.NaN); odd.putFloat(12, 0.5f); odd.putFloat(16, 0.2f); odd.putFloat(20, Float.POSITIVE_INFINITY); odd.putFloat(24, 0.002f); odd.putFloat(28, 0.998f); odd.putFloat(32, 0.0019f)
    val o = IntArray(3); ImageConversion.floatRgbToArgb(odd, 3, o)
    check(o[0] == ((0xFF shl 24) or (0 shl 16) or (255 shl 8) or 0), "negative -> 0, >1 -> 255, NaN -> 0: ${Integer.toHexString(o[0])}")
    check(o[1] == ((0xFF shl 24) or (128 shl 16) or (51 shl 8) or 255), "0.5 -> 128, 0.2 -> 51, +inf -> 255: ${Integer.toHexString(o[1])}")
    check(((o[2] shr 16) and 255) == 1 && ((o[2] shr 8) and 255) == 254 && (o[2] and 255) == 0, "rounds to nearest (0.002->1, 0.998->254, 0.0019->0)")
    // offset write and bounds
    val off = buf(10); ImageConversion.argbToFloatRgb(intArrayOf(0xFF102030.toInt()), 1, off, 4)
    check(off.getFloat(4 * 12) == 0x10 / 255f && off.getFloat(4 * 12 + 8) == 0x30 / 255f && off.getFloat(0) == 0f, "destination pixel offset respected")
    check(runCatching { ImageConversion.argbToFloatRgb(IntArray(4), 4, buf(3)) }.isFailure, "undersized destination rejected")
    check(runCatching { ImageConversion.floatRgbToArgb(buf(1), 2, IntArray(2)) }.isFailure, "undersized source rejected")
    check(runCatching { ImageConversion.argbToFloatRgb(IntArray(2), 5, buf(5)) }.isFailure, "count larger than the array rejected")
    // works with heap (non-direct) buffers and big-endian order too
    val heap = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN); ImageConversion.argbToFloatRgb(intArrayOf(0xFFFF8000.toInt(), 0xFF0000FF.toInt()), 2, heap)
    val hb = IntArray(2); ImageConversion.floatRgbToArgb(heap, 2, hb)
    check(hb[0] == 0xFFFF8000.toInt() && hb[1] == 0xFF0000FF.toInt() && heap.order() == ByteOrder.BIG_ENDIAN, "heap + big-endian buffers work and keep their order")
    println("[image conversion] $checks checks, $failures failed")
    exitProcess(if (failures == 0) 0 else 1)
}
