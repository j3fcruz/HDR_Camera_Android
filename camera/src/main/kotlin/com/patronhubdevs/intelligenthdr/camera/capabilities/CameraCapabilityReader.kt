package com.patronhubdevs.intelligenthdr.camera.capabilities

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.os.Build

/** Reads real Camera2 characteristics. No capability is assumed: missing keys become null/empty/false. */
class CameraCapabilityReader(private val manager: CameraManager) {
    constructor(context: Context) : this(context.getSystemService(Context.CAMERA_SERVICE) as CameraManager)

    /** All cameras the framework exposes (logical and, where reported, their physical members are listed in [CameraInfo.physicalCameraIds]). */
    fun readAll(): List<CameraInfo> =
        try { manager.cameraIdList.mapNotNull { id -> try { read(id) } catch (_: CameraAccessException) { null } catch (_: IllegalArgumentException) { null } } }
        catch (_: CameraAccessException) { emptyList() }

    fun read(id: String): CameraInfo {
        val c = manager.getCameraCharacteristics(id)
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        fun sizes(format: Int) = map?.getOutputSizes(format)?.map { PixelSize(it.width, it.height) }.orEmpty()
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower..it.upper }
        val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { it.lower..it.upper }
        val comp = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { it.lower..it.upper }
        val profiles: Set<Long> =
            if (Build.VERSION.SDK_INT >= 33) c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles?.toSet().orEmpty()
            else emptySet()
        return CameraInfo(
            id = id,
            facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_FRONT -> Facing.FRONT
                CameraMetadata.LENS_FACING_BACK -> Facing.BACK
                CameraMetadata.LENS_FACING_EXTERNAL -> Facing.EXTERNAL
                else -> Facing.UNKNOWN
            },
            hardwareLevel = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> HardwareLevel.LEGACY
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> HardwareLevel.LIMITED
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> HardwareLevel.FULL
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> HardwareLevel.LEVEL_3
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> HardwareLevel.EXTERNAL
                else -> HardwareLevel.UNKNOWN
            },
            capabilities = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()?.mapNotNull(::capabilityOf)?.toSet().orEmpty(),
            isoRange = iso,
            exposureTimeRangeNs = exp,
            aeCompensationRange = comp,
            aeCompensationStepEv = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toDouble() ?: 0.0,
            minFocusDistanceDiopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            maxDigitalZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
            flashAvailable = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false,
            jpegSizes = sizes(ImageFormat.JPEG),
            rawSizes = sizes(ImageFormat.RAW_SENSOR),
            awbModes = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet().orEmpty(),
            videoStabilizationModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toSet().orEmpty(),
            opticalStabilization = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) ?: false,
            physicalCameraIds = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds else emptySet(),
            dynamicRangeProfiles = profiles,
            sensorPixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { PixelSize(it.width, it.height) },
        )
    }

    private fun capabilityOf(v: Int): Capability? = when (v) {
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> Capability.MANUAL_SENSOR
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> Capability.MANUAL_POST_PROCESSING
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> Capability.RAW
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> Capability.BURST_CAPTURE
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> Capability.LOGICAL_MULTI_CAMERA
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS -> Capability.READ_SENSOR_SETTINGS
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING -> Capability.PRIVATE_REPROCESSING
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING -> Capability.YUV_REPROCESSING
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR -> Capability.ULTRA_HIGH_RESOLUTION_SENSOR
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT -> Capability.DYNAMIC_RANGE_TEN_BIT
        else -> null
    }

    /** True when the camera lists 10-bit HLG. Safe on every API level. */
    fun supportsHlg10(info: CameraInfo): Boolean = Build.VERSION.SDK_INT >= 33 && DynamicRangeProfiles.HLG10 in info.dynamicRangeProfiles
}
