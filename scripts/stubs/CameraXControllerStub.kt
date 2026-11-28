package com.patronhubdevs.intelligenthdr.camera.x
// NOT part of the Gradle build. SIGNATURE-ONLY stand-in for the real CameraXController (CameraX jars are unavailable offline). Used purely to type-check callers.
import android.content.Context
import com.patronhubdevs.intelligenthdr.camera.capabilities.CameraInfo
import com.patronhubdevs.intelligenthdr.camera.capabilities.DeviceFeatures
import com.patronhubdevs.intelligenthdr.camera.capture.Metering
class CameraXController(context: Context) {
    val info: CameraInfo? = null; val features: DeviceFeatures? = null
    val hasFront: Boolean = false; val hasBack: Boolean = false; val isBound: Boolean = false
    fun metering(): Metering? = null
    fun takeJpeg(timeoutMs: Long = 20_000): CapturedJpeg = TODO()
    class FrameGeometry(val width: Int, val height: Int, val crop: android.graphics.Rect?, val fullWidth: Int, val fullHeight: Int, val rotationDegrees: Int)
    fun frameGeometry(): FrameGeometry? = null
    fun frameSize(): Pair<Int, Int> = TODO()
    fun setBracketExposure(timeNs: Long, iso: Int) {}
    fun clearBracketExposure() {}
    fun setEvIndex(index: Int) {}
    fun unbind() {}
    fun lockCaptureRotation() {}
    fun unlockCaptureRotation() {}
    val currentUserEvIndex: Int = 0
}
