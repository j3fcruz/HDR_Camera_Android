# IMPLEMENTATION_STATUS — PatronHubDevs Intelligent HDR Camera
Publisher: PatronHubDevs IT Services · Package: `com.patronhubdevs.intelligenthdr`
Last updated: 2026-11-19 (rev 11) · See BUILD_REPORT.md, TEST_REPORT.md, RELEASE_NOTES.md

**Gate: no APK built. M1 not passed.** First real Windows run (developer-reported): `clean` succeeded; `test`/`assemble*` failed on a compileSdk requirement (fixed in rev 9, not yet re-run). Blocker: the real repository, Android SDK/NDK, Gradle and Maven access are absent from this environment (verified by command, rev 7). Nothing below claims otherwise.

Levels: **executed-native** (x86-64 + ASan/UBSan/TSan; AArch64 under QEMU *emulation*) · **executed-JVM** (desktop HotSpot, not ART) · **type-checked** (vs API-34 `android.jar`, never run).
Legend: ✅ done with evidence · 🟡 type-checked/authored only · ⬜ not started · ⛔ blocked

| Item | Implemented | Compiled | Unit-tested | Instrumentation | Device | Release verified |
|---|---|---|---|---|---|---|
| PH-CIE engine (fusion, alignment, ghosts, WB, CCM+NEON, denoise, tonemap, sharpen, in-place finish, validation) | ✅ | ✅ x86-64, AArch64 | ✅ 269 checks × 4 configs | ⬜ | ⬜ | ⬜ |
| C ABI + JNI shim (7 exports) | ✅ | ✅ vs real `jni.h`, both archs | ✅ | ⬜ | ⬜ | ⬜ |
| Kotlin bridge (`imaging/hdr`), buffer/cancel API | ✅ | ✅ kotlinc | ✅ executed-JVM, 15 checks | ⬜ | ⬜ | ⬜ |
| R8 keep rules, `imaging/hdr/build.gradle.kts` | ✅ authored | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| `HdrCaptureWorkflow` + `FloatBufferPool` (capture→fuse→in-place finish, leak-free on every path) | ✅ | ✅ | ✅ executed-JVM with real native engine, 30 checks | ⬜ | ⬜ | ⬜ |
| `BracketPlanner`, `FeaturePolicy`, `CameraInfo` | ✅ | ✅ | ✅ 26 checks | ⬜ | ⬜ | ⬜ |
| `ProcessingQueue` state machine (+ `JobStore` port, in-memory store) | ✅ | ✅ | ✅ 29 checks incl. concurrency | ⬜ | ⬜ | ⬜ |
| `CameraCapabilityReader`, `MediaStoreWriter` | ✅ | 🟡 type-checked | ⬜ | ⬜ | ⬜ | ⬜ |
| Room-backed `JobStore`, DAOs, entities, migrations | ⬜ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| WorkManager worker driving the queue | ⬜ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| CameraX preview/capture adapter (`BracketFrameSource`), Camera2 manual requests | ⬜ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| `:app` module, 6 Compose screens, navigation, permissions, settings (DataStore) | ⬜ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| Gallery, sharing, before/after comparison | ⬜ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| Video HDR / encoding; LiteRT + models | ⬜ | ⬜ | ⬜ | ⬜ | ⬜ | ⬜ |
| Gradle project: `settings`/root build/6 module builds, version catalog (each version tagged verified/candidate), wrapper 9.4.1, signing via git-ignored `keystore.properties` | ✅ | 🟡 `clean` BUILD SUCCESSFUL on the developer's Windows machine (reported); `assemble*`/`test` failed on compileSdk 36→ fixed to 37, **re-run pending** | static checks only | ⬜ | ⬜ | ⬜ |
| `:app` — launcher activity + **Device Compatibility screen** (Camera2 capabilities, native self-test) | ✅ (1 of 6 screens) | 🟡 `DiagnosticsReport.kt` type-checked; Compose `MainActivity.kt` unverified | ⬜ | ⬜ | ⬜ | ⬜ |
| Debug APK / Release APK / signing | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ | ⛔ |
| Perspective alignment, optical flow, RAW/demosaic, NEON for heavy loops, noise calibration from `SENSOR_NOISE_PROFILE` | ⬜ | ⬜ | ⬜ | ⬜ | ⬜ | ⬜ |

## Rev 11 (device feedback)
Rev 10 **was built and installed by the developer** (screenshots, Xiaomi 2201117TG, Android 13): Compose screens, CameraX controller and preview work. Capture was blocked by a main-thread wait on a CameraX future (audit finding M-02, reproduced; severity raised to High). Fixed in `CameraXController.kt` + new pure `ManualOptionPlanner` (8 new JVM checks); **device re-test pending**. JVM checks now 163.

## Rev 10 additions (HDR camera application)
| Item | Implemented | Compiled | Unit-tested | Device |
|---|---|---|---|---|
| Alignment fix: periodic-content tie-break (multi-hypothesis MTB) + identity validation + sub-pixel border tolerance | ✅ | ✅ x86-64/AArch64/ARMv7/clang | ✅ 317 native checks (new periodic tests fail 30 checks on the old engine) | phone self-test showed the bug (7.3%); re-run pending |
| Capture planner (manual / AE-compensation / single-frame), settings validation, RAM budget, manual-control mapping | ✅ | ✅ | ✅ 34 JVM checks | ⬜ |
| `ImageConversion`, `HdrCaptureWorkflow.fuseOnly` (Studio path) | ✅ | ✅ | ✅ 11 + 40 JVM checks, bit-identical to in-place path | ⬜ |
| `SqliteJobStore` (`patronhub_camera.db`), `SettingsStore`, MediaStore EXIF helpers | ✅ | 🟡 type-checked vs android.jar | ⬜ (needs device) | ⬜ |
| `CaptureCoordinator`, `StudioSession`, `AppContainer`, `ImageLoader`, `CameraXFrameSource`, `JpegFrames` | ✅ | 🟡 type-checked (controller stubbed) | partially via workflow tests | ⬜ |
| `CameraXController` (CameraX + Camera2 interop) | ✅ | ⛔ not compiled here | ⬜ | ⬜ |
| 6 Compose screens + navigation, manifest (no INTERNET) | ✅ | ⛔ not compiled here | ⬜ | ⬜ |
| ABIs arm64-v8a, armeabi-v7a, x86_64 | ✅ | native ✅ per ABI (QEMU); Gradle/NDK ⛔ not run | ✅ | ⬜ |
**State of play:** the previous revision (Gradle foundation + diagnostics screen) was built and run by the developer on a real phone; this revision's new code has not yet been built by anyone. Native: 317 checks/config. JVM: 155 checks.

## Evidence
`native/imaging/evidence/` (release 0 warnings; ASan/UBSan; TSan 0 races; AArch64+QEMU `neon_enabled=1`; JNI compile incl. 16 KB alignment; benchmarks) · `build-evidence/` (`jvm_jni_smoke` 15, `jvm_pure_logic` 26, `jvm_queue` 29, `jvm_workflow` 30, `android_src_compile`). Reproduce: `bash native/imaging/verify.sh`; `scripts/run_jvm_checks.sh`.

## Measured (host x86-64, 1 core, synthetic; NOT phone numbers)
12 MP finishing: 690 MB → **233 MB**, 5.1 s → 4.2 s (output bit-identical). Not re-measured after the rev-7 sampler fix (fusion path only). Fusion inside the workflow: median 0.37%, p95 1.0%, worst 2.2% including borders.

## Defects fixed this revision
Fusion border dropout (92% error at image edge with sub-pixel transforms) · radiance-unit/noise-model coupling (workflow normalises to median exposure) · plus earlier: validation-before-mutation, Kotlin/framework API mistakes, floating-point EV threshold. Regression test for the border bug fails on the old code (4 checks) and passes on the fix.

## Known limitations
Synthetic data only; no real captures; JNI not run under ART; Camera2/MediaStore never executed; EXIF-via-fd and scoped-storage behavior unverified across API 26–35; noise model uncalibrated (defaults ≈ no adaptive smoothing); alignment is translation+rotation only; gray-world WB limits; thread scaling unmeasured; QEMU proves ARM64 correctness, not speed.
