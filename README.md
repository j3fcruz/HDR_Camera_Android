# PatronHubDevs Intelligent HDR Camera — complete Gradle project
Publisher: PatronHubDevs IT Services · `applicationId`: `com.patronhubdevs.intelligenthdr` · minSdk 26 · ABIs: arm64-v8a, armeabi-v7a, x86_64

A native Android HDR camera: capture an exposure bracket, align and fuse it with the in-house C++ engine (PH-CIE), tone-map, and save a JPEG next to its untouched original.

## Build (Windows PowerShell, from this folder)
```powershell
Get-ChildItem -Recurse scripts\*.ps1 | Unblock-File          # once; scripts from a zip are blocked otherwise
.\gradlew.bat --stop
.\gradlew.bat clean test testDebugUnitTest assembleDebug assembleRelease --continue
adb install -r app\build\outputs\apk\debug\app-debug.apk       # adb: %LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
```
Prerequisites: JDK 17+, Android SDK Platform 37, NDK 28.2.13676358, CMake 3.22.1 (Gradle auto-installs missing SDK packages once licenses are accepted).
Release signing: copy `keystore.properties.example` → `keystore.properties` (git-ignored). Without it the release APK is **unsigned**.

## What the app does
| Screen | Function |
|---|---|
| **Camera** | live preview, HDR / Photo modes, front/rear switch, tap-to-focus, pinch zoom, flash (Photo mode), progress + cancel, permission/no-camera/error states, live "HDR plan" for this exact camera |
| **HDR Studio** | the last fused capture is kept as linear radiance: change detail / shadows / highlights / saturation / denoise / sharpen live, compare with the original, save as a new photo |
| **Gallery** | MediaStore grid, full-screen viewer, **before/after slider**, share, delete |
| **Manual** | shutter, ISO, exposure compensation, focus distance, white-balance presets — each shown only if this camera supports it (with the reason if not) |
| **Queue** | persistent job history (SQLite `patronhub_camera.db`), progress, cancel, restart recovery |
| **Settings** | frames (3/5/7), EV step, resolution (Fast/Balanced/High), alignment, JPEG quality, keep original, GPS opt-in, default look, device compatibility report, privacy |

## "Compatible with all devices" = graceful degradation (never a promise the hardware cannot keep)
| Situation | What the app does |
|---|---|
| Camera has manual sensor control | exact shutter/ISO per frame, with clipping to sensor limits reported honestly |
| No manual control, has exposure compensation (most phones) | brackets with AE compensation |
| Less than 1 EV of real exposure range | falls back to single-frame enhancement and says so |
| Manual range too tight to give a useful spread | picks whichever strategy gives the wider real spread |
| Low RAM / big frames | caps frame count and resolution from RAM; refuses with a clear message if a job cannot fit |
| No camera hardware / permission denied | explanatory screens; Gallery, Studio, Settings still work; `uses-feature camera` is `required="false"` |
| 32-bit ARM, 64-bit ARM, x86_64 | three ABIs; the native engine's tests pass for each |
| Android 8 → 17 | scoped storage on 10+, legacy write permission only on 8/9, API-guarded Camera2 calls |
The planner/policy logic has 34 unit tests on realistic device profiles (flagship, mid-range, legacy, tiny-range, tight-manual).

## Verified vs not (honest)
| Verified here (and how) | Not verified — please test |
|---|---|
| Native engine: **317 checks** in Release, ASan/UBSan, TSan, AArch64 + ARMv7 under QEMU, clang | any real-camera HDR capture (never run end to end) |
| Kotlin ↔ native through JNI on a JVM: **163 checks** (workflow, planner/option planner, queue, conversion, JNI, logic) | `CameraXController.kt` and all Compose screens (not compiled in the authoring environment) |
| Non-UI Kotlin type-checks against the real `android.jar` (coordinator, container, SQLite store, MediaStore/EXIF, frame source) | EXIF writes / scoped-storage behaviour on real devices, R8 release run, signing |
| An earlier revision built and ran on your Xiaomi 2201117TG (Android 13): native library loaded via JNI, cameras read correctly | performance and memory on real phones (host numbers only) |

## Results from a real phone (Xiaomi 2201117TG, Android 13)
- Rev 10 built, installed and ran: all six tabs appear, the live preview works, capabilities are read, and the HDR plan is computed.
- **Capture was blocked** by `Camera error: Waited 4 seconds ... clearCaptureRequestOptions`. Cause: the bind callback (main thread) waited on a CameraX future that cannot complete until the main thread is free, so every bind timed out and the shutter stayed disabled. **Fixed in rev 11** (never wait on camera futures on the main thread; send nothing when no manual option is set; capabilities are best-effort). Not yet re-verified on the phone.
- If capture still fails, the red text on the Camera screen / the Queue tab shows the exact stage and message; please send it.

## Honest limitations
- Frames come from the camera's **JPEG** pipeline, which already applies its own tone curve; the fusion models a plain sRGB response, so results are good but not RAW-grade. YUV/RAW capture is the next quality step.
- HDR works at 2–6 MP (memory); full-resolution output needs tiled processing.
- Denoise noise parameters are uncalibrated defaults; alignment handles shift + rotation (not perspective or moving-subject inpainting; moving subjects are rejected per pixel).
- Not implemented: video capture, LiteRT/AI models, Room (the SQLite store is used instead), RAW/DNG.

## If the build fails (in the order I expect)
1. **`CameraXController.kt`** — the only file using CameraX/Camera2-interop APIs (`Camera2Interop`, `ResolutionSelector`, `OnImageCapturedCallback`). Fix names/signatures there; nothing else touches CameraX.
2. **Compose screens (`app/.../ui`)** — standard Material3/Navigation APIs; candidate versions are tagged in `gradle/libs.versions.toml` (update with `scripts\resolve_versions.ps1`).
3. **Lint `UnsafeOptInUsageError`** — the controller uses `@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)`.
Paste the exact error text; fix the cause, do not disable checks.

## Modules
`:app` UI · `:domain` pure Kotlin (planner, policy, queue, settings, mapping) · `:imaging:hdr` JNI bridge + workflow + builds PH-CIE via CMake/NDK · `:camera` Camera2 reader + CameraX controller · `:core:media` MediaStore/EXIF · `:core:data` settings + SQLite queue · `native/imaging` the C++ engine and its tests.
Reproduce the checks: `bash native/imaging/verify.sh` and `scripts/run_jvm_checks.sh` (see header for env vars).
