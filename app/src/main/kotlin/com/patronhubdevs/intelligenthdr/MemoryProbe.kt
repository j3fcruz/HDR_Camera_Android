package com.patronhubdevs.intelligenthdr

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import com.patronhubdevs.intelligenthdr.imaging.hdr.NativeBuffers
import com.patronhubdevs.intelligenthdr.settings.MemorySample
import com.patronhubdevs.intelligenthdr.settings.MemorySnapshot

/**
 * Reads the process's memory for the budget (before a capture) and for the diagnostics (during it). Only numbers: no image data, no paths.
 * Java heap = what the ART growth limit applies to (Runtime.maxMemory, e.g. 256 MiB). Frame buffers are native malloc memory and are counted separately.
 */
object MemoryProbe {
    fun snapshot(context: Context): MemorySnapshot {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        return MemorySnapshot(rt.maxMemory(), rt.totalMemory() - rt.freeMemory(), mi.availMem, mi.totalMem, am.isLowRamDevice)
    }

    fun sample(retainedFrames: Int, activeJobs: Int): MemorySample {
        val rt = Runtime.getRuntime()
        return MemorySample(
            javaHeapUsed = rt.totalMemory() - rt.freeMemory(), javaHeapMax = rt.maxMemory(),
            nativeHeapAllocated = Debug.getNativeHeapAllocatedSize(), frameBufferBytes = runCatching { NativeBuffers.allocatedBytes() }.getOrDefault(-1L),
            retainedFrames = retainedFrames, activeJobs = activeJobs,
        )
    }
}
