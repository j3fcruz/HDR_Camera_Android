package com.patronhubdevs.intelligenthdr.camera.capabilities

/** Framework-independent description of one camera, filled by [CameraCapabilityReader] and consumed by [FeaturePolicy]. */
data class PixelSize(val width: Int, val height: Int) { val megapixels: Double get() = width.toDouble() * height / 1_000_000.0 }

enum class Facing { FRONT, BACK, EXTERNAL, UNKNOWN }
enum class HardwareLevel { LEGACY, LIMITED, FULL, LEVEL_3, EXTERNAL, UNKNOWN }
enum class Capability { MANUAL_SENSOR, MANUAL_POST_PROCESSING, RAW, BURST_CAPTURE, LOGICAL_MULTI_CAMERA, READ_SENSOR_SETTINGS, PRIVATE_REPROCESSING, YUV_REPROCESSING, ULTRA_HIGH_RESOLUTION_SENSOR, DYNAMIC_RANGE_TEN_BIT }

data class CameraInfo(
    val id: String,
    val facing: Facing,
    val hardwareLevel: HardwareLevel,
    val capabilities: Set<Capability>,
    val isoRange: ClosedRange<Int>?,
    val exposureTimeRangeNs: ClosedRange<Long>?,
    val aeCompensationRange: ClosedRange<Int>?,
    val aeCompensationStepEv: Double,
    val minFocusDistanceDiopters: Float,
    val maxDigitalZoom: Float,
    val flashAvailable: Boolean,
    val jpegSizes: List<PixelSize>,
    val rawSizes: List<PixelSize>,
    val awbModes: Set<Int>,
    val videoStabilizationModes: Set<Int>,
    val opticalStabilization: Boolean,
    val physicalCameraIds: Set<String>,
    val dynamicRangeProfiles: Set<Long>,
    val sensorPixelArray: PixelSize?,
)
