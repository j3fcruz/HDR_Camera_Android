# DEVICE_COMPATIBILITY — hardware-dependent requirements (M0)
Nothing below has been device-verified. Each row needs a physical-device run recorded in `docs/device-reports/<model>.json` before Device-verified is ticked.

| Feature | Probe | Needs physical device |
|---|---|---|
| Hardware level (LEGACY/LIMITED/FULL/LEVEL_3) | `INFO_SUPPORTED_HARDWARE_LEVEL` | yes |
| Manual ISO/shutter | `SENSOR_INFO_SENSITIVITY_RANGE`, `EXPOSURE_TIME_RANGE`, `MANUAL_SENSOR` capability | yes |
| RAW/DNG | `REQUEST_AVAILABLE_CAPABILITIES_RAW`, RAW_SENSOR stream map | yes |
| Burst / bracketing | `BURST_CAPTURE`, `MAX_NUM_OUTPUT_*`, per-frame manual control | yes |
| 10-bit HDR / Ultra HDR JPEG_R | `REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES`, `ImageFormat.JPEG_R` | yes |
| CameraX Extensions (Night/HDR) | `ExtensionsManager.isExtensionAvailable` | yes |
| 4K / 8K video | `CamcorderProfile`, `MediaCodecList` encoder caps, sustained-run test | yes |
| Stabilization | `CONTROL_VIDEO_STABILIZATION_MODE` incl. preview stabilization | yes |
| NPU | LiteRT accelerator query (Qualcomm/MediaTek only per docs) | yes |
| Thermal | `PowerManager.getThermalHeadroom`, status listener | yes |

Rules: no hardcoded capabilities; unsupported = hidden/disabled in UI; emulator results are never counted as sensor verification.
