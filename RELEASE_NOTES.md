# RELEASE_NOTES — PatronHubDevs Intelligent HDR Camera
Publisher: PatronHubDevs IT Services · Package: `com.patronhubdevs.intelligenthdr`

## Release status: NOT RELEASED — rev 10 not yet built by the developer (previous revision's debug/release builds succeeded on the developer's machine)
No debug or release APK exists, nothing has been installed on a device, no signing configuration exists.

## New in rev 10
Camera, HDR Studio (live re-tone-mapping), Gallery (before/after slider, share, delete), Manual controls, persistent Queue and Settings screens; capability-driven HDR planning (manual-sensor / exposure-compensation / single-frame); memory budgeting; ARMv7 + x86_64 support; fix for a misalignment on periodic scenes found on a real phone.

## What exists in this repository (all verified at the stated level only; see TEST_REPORT.md)
- **PH-CIE native engine (C++17):** multi-frame HDR fusion with exposure-invariant alignment (translation + rotation, sub-pixel), ghost rejection, tiled/multithreaded/zero-copy fusion with cancellation, white balance, 3×3 color matrix (NEON path), adaptive denoise, edge-aware sharpening, local tone mapping with detail/shadow/highlight controls, and an in-place finishing pipeline (host peak 233 MB at 12 MP vs 690 MB before; x86 figure, not a phone measurement).
- **C ABI + JNI shim** (7 exports, hidden visibility, 16 KB-aligned AArch64 build) and **Kotlin bridge** executed from a desktop JVM.
- **Kotlin logic (JVM-tested):** exposure-bracket planner, capability→feature policy, capture workflow with pooled direct buffers and cancellation, persistent-job queue state machine.
- **Android-framework Kotlin (type-checked only):** Camera2 capability reader, MediaStore writer (pending-write, list, delete, EXIF copy with opt-in GPS).
- Gradle module file and R8 keep rules for the native module (never built).

## Not in this release (does not exist yet)
Application module and UI, CameraX capture adapter, Camera2 manual-control requests, Room, WorkManager, gallery/sharing, video, LiteRT and models, settings, permissions flow, release signing.

## Known issues / limitations
- Denoise noise model (`a`, `b`) is not yet calibrated from `SENSOR_NOISE_PROFILE`; defaults give essentially no adaptive smoothing. Radiance is in units of the median-exposure frame.
- Alignment handles translation + rotation only (no perspective, no local motion); ghost handling is per-pixel rejection.
- Gray-world white balance fails on dominantly coloured scenes; pass camera gains when known.
- Tested on synthetic data only; defaults for tone mapping, denoise and sharpening are not perceptually validated.
- ARM64 correctness verified under emulation; no real-device speed or memory measurement; no NEON speedup claimed.
- Camera2/MediaStore behavior across API 26–35 (scoped storage, EXIF writes through file descriptors) is unverified.
