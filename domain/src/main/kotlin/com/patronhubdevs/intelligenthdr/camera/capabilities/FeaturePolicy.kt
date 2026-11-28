package com.patronhubdevs.intelligenthdr.camera.capabilities

/** What the app may OFFER for a camera. Derived only from reported characteristics, never hardcoded per device. */
data class DeviceFeatures(
    val manualExposure: Boolean,          // manual ISO + shutter through Camera2
    val manualFocus: Boolean,
    val rawCapture: Boolean,
    val burstCapture: Boolean,
    val manualWhiteBalance: Boolean,
    val evCompensationBracketing: Boolean, // fallback bracketing through AE compensation (CameraX-compatible)
    val maxEvCompensation: Double,
    val bracketingMode: BracketingMode,
    val tenBitHdrVideo: Boolean,
    val flash: Boolean,
    val maxJpeg: PixelSize?,
)
enum class BracketingMode { MANUAL_SENSOR, AE_COMPENSATION, NONE }

object FeaturePolicy {
    const val AWB_MODE_OFF = 0  // CameraMetadata.CONTROL_AWB_MODE_OFF (stable framework constant, duplicated to keep this class pure)

    fun decide(i: CameraInfo): DeviceFeatures {
        val manualSensor = Capability.MANUAL_SENSOR in i.capabilities && i.isoRange != null && i.exposureTimeRangeNs != null &&
            i.hardwareLevel != HardwareLevel.LEGACY
        val compSpan = i.aeCompensationRange?.let { (it.endInclusive - it.start) * i.aeCompensationStepEv } ?: 0.0
        val maxComp = i.aeCompensationRange?.let { maxOf(kotlin.math.abs(it.start), kotlin.math.abs(it.endInclusive)) * i.aeCompensationStepEv } ?: 0.0
        val evBracketing = i.aeCompensationRange != null && i.aeCompensationStepEv > 0.0 && compSpan >= 4.0 - 1e-6 // needs about -2..+2 EV; tolerance because steps like 1/6 are inexact in binary floating point
        return DeviceFeatures(
            manualExposure = manualSensor,
            manualFocus = i.minFocusDistanceDiopters > 0f && (Capability.MANUAL_SENSOR in i.capabilities || i.hardwareLevel >= HardwareLevel.FULL),
            rawCapture = Capability.RAW in i.capabilities && i.rawSizes.isNotEmpty(),
            burstCapture = Capability.BURST_CAPTURE in i.capabilities,
            manualWhiteBalance = AWB_MODE_OFF in i.awbModes && Capability.MANUAL_POST_PROCESSING in i.capabilities,
            evCompensationBracketing = evBracketing,
            maxEvCompensation = maxComp,
            bracketingMode = when { manualSensor -> BracketingMode.MANUAL_SENSOR; evBracketing -> BracketingMode.AE_COMPENSATION; else -> BracketingMode.NONE },
            tenBitHdrVideo = Capability.DYNAMIC_RANGE_TEN_BIT in i.capabilities && i.dynamicRangeProfiles.size > 1,
            flash = i.flashAvailable,
            maxJpeg = i.jpegSizes.maxByOrNull { it.width.toLong() * it.height },
        )
    }
}
