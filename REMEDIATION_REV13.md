# REMEDIATION_REV13 — implementation of the Phase 1 audit findings

Built on rev 12. **Nothing here was compiled with Gradle or run on a device** (no Android SDK / CameraX / Maven in the authoring environment).
Executed: `PureLogicTest` (domain, plain `kotlinc` 2.2.10 + JVM): **32 checks, 0 failed** (26 existing + 6 new storage-policy checks).
Not executed: Gradle build, lint, Android-source type-check (no android.jar), instrumented/UI tests, release/R8 build.

| ID | Status | Change | Files |
| --- | --- | --- | --- |
| F-01 | Implemented | `READ_EXTERNAL_STORAGE` (maxSdk 28) added; on API 26-28 the shutter and Gallery ask for storage permission first. Pure rule `StoragePolicy` + 6 tests | `AndroidManifest.xml`, `domain/.../settings/StoragePolicy.kt`, `ui/StoragePermission.kt`, `ui/CameraScreen.kt`, `ui/GalleryScreen.kt`, `PureLogicTest.kt` |
| F-02 | Done in rev 11/12 | unchanged here; still needs a device re-test | `CameraXController.kt`, `CameraScreen.kt` |
| F-03 | Partly | CI wrapper-validation; `scripts/harden_gradle.sh` writes the wrapper SHA-256, `verification-metadata.xml` and lockfiles. **Not run** (needs network). `gradlePluginPortal()` left in place (accepted risk, removal needs a build to prove) | `.github/workflows/ci.yml`, `scripts/harden_gradle.sh` |
| F-04 | Partly | line-number attributes for readable crash traces, mapping file uploaded by CI. Release build still never run | `app/proguard-rules.pro`, `.github/workflows/ci.yml` |
| F-05 | Partly | CI workflow (unit tests, lint, debug + unsigned release). `androidTest`, UI tests and wiring `:imaging:hdr` smoke tests into Gradle not done | `.github/workflows/ci.yml` |
| F-06 | Implemented | job-table recovery moved off the main thread; HDR jobs wait on a latch so recovery cannot touch a new job | `AppContainer.kt`, `CaptureCoordinator.kt` |
| F-07 | Partly | nav labels, camera and gallery-permission text in `strings.xml`; content descriptions for preview and shutter; decorative emoji hidden from TalkBack. Other screens still hardcode English | `strings.xml`, `MainActivity.kt`, `CameraScreen.kt`, `GalleryScreen.kt` |
| F-08 | Implemented | delete maps `SecurityException` to a readable message shown in the viewer | `MediaStoreWriter.kt`, `GalleryScreen.kt` |
| F-09 | Implemented (label only) | option relabelled to say it only keeps GPS tags the camera already wrote; no behavior or permission change | `SettingsScreen.kt` |
| F-10 | Implemented | unused catalog entries removed (Room, WorkManager, DataStore, LiteRT, KSP, lifecycle-compose, camera-extensions) | `gradle/libs.versions.toml` |
| F-11 | Implemented | manual controls saved in a small SharedPreferences file and clamped on load | `AppContainer.kt` |
| F-12 | Not changed | theme/edge-to-edge needs on-device verification | - |

## Permissions / policy changes (approved by "implement all")
Added `READ_EXTERNAL_STORAGE` with `maxSdkVersion=28`. No other permission, package ID, signing, schema or data-format change.

## Rollback
Each row is independent: revert the listed files. No data migration: SQLite schema v1 unchanged; new SharedPreferences file `manual_state` is ignored by older builds.
Removing catalog entries is reversible by re-adding them; nothing referenced them.

## Next steps on your machine
1. `scripts/harden_gradle.sh` (commit the wrapper checksum, `verification-metadata.xml`, lockfiles after reviewing the diff).
2. `./gradlew testDebugUnitTest lintDebug assembleDebug`; fix any compile error in the touched Compose files first.
3. Test on the phone (camera bind) and an API 26-28 emulator (storage prompt, save, Gallery).

## Addendum (rev 13b): re-audit findings F-13 to F-17
Executed (domain, kotlinc 2.2.10 + JVM): pure-logic 32/0, planner 43/0 (1 new), queue 29/0 failed. Not executed: Gradle, lint, Android compile, device.

| ID | Status | Change | Files |
| --- | --- | --- | --- |
| F-13 | Implemented | `dependencyLocking { lockAllConfigurations() }` added for all projects so `--write-locks` actually writes lockfiles. Until lockfiles are committed it changes nothing; once committed, any version drift fails the build | `build.gradle.kts` |
| F-14 | Implemented | Camera tab re-applies the saved manual controls after every successful bind | `ui/CameraScreen.kt`, `ui/ManualScreen.kt` (`applyManual` now `internal`) |
| F-15 | Implemented | saved EV index clamped to the camera's range (`ManualMapping.clampEvIndex`, 1 new check) | `ManualMapping.kt`, `ManualScreen.kt`, `PlannerTest.kt` |
| F-16 | Implemented | "Open app settings" button on the storage-denied message (Camera) and the Gallery permission screen | `ui/CameraScreen.kt`, `ui/GalleryScreen.kt`, `strings.xml` |
| F-17 | Partly | CI no longer hard-codes SDK package names (AGP downloads the pinned ones; licenses accepted). Actions still pinned by tag, not SHA | `.github/workflows/ci.yml` |

Rollback: revert the listed files; the lock setting is a two-line removal in `build.gradle.kts`. No data or permission changes.
Risk to check first on your machine: `allprojects { dependencyLocking {...} }` after the `plugins {}` block is standard Kotlin DSL but unbuilt here.

## Remaining risks and accepted exceptions
Build, lint, R8 release, device tests and API 26-28 behavior are unverified; `gradlePluginPortal()` stays; only part of the UI text is localized; actions are tag-pinned; no crash reporting or rollout plan exists.
## Release checklist (all open)
`scripts/harden_gradle.sh` run and committed - `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease` green - merged manifest checked - release APK inspected, mapping kept - phone and API 26-28 emulator pass - signing fingerprint recorded - crash/rollback owner named.

## Rev 13c: on-device UI fixes (from screenshots) 
- Gallery viewer: Delete label wrapped one letter per line because three buttons were squeezed into one row. Buttons are now single-line, labels shortened ("Compare", "Hide compare"), and the row scrolls sideways if it still overflows (`GalleryScreen.kt`).
- Manual white balance: "Shade" wrapped ("Shad/e"). `ChoiceRow` chips are single-line and the row scrolls sideways (`Components.kt`); applies to every chip row (Settings, Manual).
- Bottom navigation: "Settings" was clipped to "Setting"; label uses the smaller label style, single line (`MainActivity.kt`).
Not compiled; verify on the phone.

## Rev 14 — landscape, photo shape (ratio), rotation-safe capture

Changed: `domain/.../CaptureGeometry.kt` (new), `HdrSettings.ratio`, `SettingsStore` ("ratio"), `CameraXController` (ratio + shared ViewPort crop, capture rotation, bind reuse, main-thread-safe unbind), `AppContainer` (deferred release while a capture runs), `CameraScreen` (landscape side panel, ratio button, sensor-driven rotation, rebind rules), `MainActivity` (side nav rail in landscape, `configChanges` in manifest), `SettingsScreen` ("Photo shape").
Behaviour: 4:3 path is unchanged (no ViewPort). 16:9 / 1:1 / Full use one UseCaseGroup+ViewPort so preview and saved photo crop identically. The camera is never unbound/rebound while an HDR capture is running. Photo size stays under the 6 MP budget for every shape.
Verified: domain JVM tests only (pure 32, planner 51, queue 29; 0 failed). NOT compiled with Gradle/AGP — Android/Compose/CameraX edits are unverified until `./gradlew :app:assembleDebug` is run.
Rollback: restore rev13c zip; or set ratio default/UI to R4_3 only (the picker is the only entry point to the new paths).
Device test: portrait + landscape; each shape (preview vs saved photo crop); system rotation lock on/off; rotate and switch tabs mid-capture; front camera.

## Build 2026.11.25 — zoom
Camera: pinch (existing) + new −/1.0x/+ buttons (tap the value to reset), double-tap toggles 1x/2x; all clamped to the lens zoom range. Gallery viewer: pinch / drag / double-tap (fit ↔ 2.5x), pan clamped to the image edges, "Fit" button while zoomed. Settings → About added; versionName 2026.11.25, versionCode 2026112501. Unverified: not compiled with Gradle.

## Build 2026.11.25.2 — UI/UX pass
Audit → fixes: (1) delete had no confirmation → confirm dialog (also tells the original is deleted too); Restore defaults confirm. (2) No edge-to-edge/dark launch theme (white flash, unreadable status-bar icons on dark) → `enableEdgeToEdge()`, `Theme.PatronHub` day/night platform themes. (3) Stock purple baseline → fixed brand palette `ui/Theme.kt` (amber accent, light+dark). (4) Text "HDR" button shutter → ring shutter with haptic, amber for HDR. (5) Queue cards showed raw session ids → "HDR capture" + coloured state. (6) Viewer: photo counter + prev/next, no stale photo while next loads. (7) Section titles with divider/accent, slider values highlighted + slider accessibility labels, centred empty states.
Not done (recommended): vector nav icons instead of emoji, swipe paging in viewer, first-run tips, localisation of remaining strings. Unverified: not compiled with Gradle.

## Build 2026.11.26 — Phase 2 remediation of the build 2026.11.25.2 audit
| Finding | Action |
|---|---|
| F-02 supply chain | `gradlePluginPortal` restricted to `org.jetbrains.kotlin*`; CI guard step added. NOT done (needs network + SDK, no secrets): wrapper `distributionSha256Sum`, `verification-metadata.xml`, lockfiles → run `scripts/harden_gradle.sh` and commit. Action SHA pinning not done (no way to resolve SHAs here). |
| F-05 job store | `JobState.parseOrFailed` + no-op `onDowngrade` (nothing dropped; no data-format change). Test in `QueueTest`. |
| F-06 UI state | `hdrMode`, `front`, `flashIndex` use `rememberSaveable`. |
| F-07 threads | polling thread replaced by an app-scoped coroutine with a 5-minute timeout; cancelled when the Camera tab returns. |
| F-12 backup | `dataExtractionRules` + `fullBackupContent` exclude everything (allowBackup stays false). |
| F-15 stale reports | STALE banner on BUILD_REPORT.md / TEST_REPORT.md. |
Accepted, not fixed: F-01 (needs a Gradle build), F-03 (version provenance), F-04 (instrumented tests), F-08, F-09 (strings/icons), F-10, F-11, F-13.
Rollback: restore the 2026.11.25.2 zip; no database or settings format changed. Unverified: not compiled with Gradle.

## Build 2026.11.26.1 — Official About (v1.1) and wrapper checksum
- About: `ui/AboutScreen.kt` (Settings → About this app), identity/changelog in `domain/.../about/About.kt`, 25 JVM checks in `AboutTest.kt` (HTTPS-only links, unknown version shows no changelog, newest changelog entry must equal `versionName` in `app/build.gradle.kts`). Values read at runtime: version/build number (PackageInfo), application ID, build type (debuggable flag), Android version, ABIs, native engine status. No product website is assigned, so that entry is omitted. No WebView, no INTERNET permission needed (link opens the default browser).
- Rule from now on: every bump of `versionName` needs a matching `Changelog` entry (the JVM check fails otherwise); zips are named `patronhub-hdr-camera-<versionName>.zip`.
- Wrapper: `distributionSha256Sum=2ab2958f…ec6cb` for gradle-9.4.1-bin.zip, read twice from Gradle's official release data (services.gradle.org/versions/9). A second independent source could not be fetched. Status: PARTIALLY VERIFIED. `./gradlew --version` was not run (no Gradle here); a wrong value fails loudly with the expected/actual pair. Check with: `curl -sL https://services.gradle.org/distributions/gradle-9.4.1-bin.zip.sha256`. Rollback: delete that one line.
- Unverified: Compose code not compiled with Gradle.

## Build 2026.11.26.2 — first real Gradle run, compile fix
Evidence supplied by the owner (Windows, `gradlew.bat --stop, clean, testDebugUnitTest, lintDebug, assembleDebug`, build 2026.11.26.1): wrapper checksum accepted (the daemon started), `clean` OK, `:domain`, `:core:data`, `:core:media`, `:imaging:hdr`, `:camera` compiled and `:domain:test` ran without failure; `:app:compileDebugKotlin` FAILED with exactly two errors, both `SettingsScreen.kt` (lines 60 and 76): `var … by remember { mutableStateOf(false) }` without `import androidx.compose.runtime.setValue` (introduced by my Restore-defaults dialog and About button). Fix: the import. Because Kotlin reports every error of a module, no other app source had a compile error in that run. `lintDebug` and `assembleDebug` have NOT run yet; the next run decides.
Audit: every `var … by` file in :app was checked for both `getValue` and `setValue` imports; SettingsScreen was the only one missing.

## Build 2026.11.26.3 — lint fix
Owner's run of build 2026.11.26.2 (`clean, testDebugUnitTest, lintDebug, assembleDebug`): `testDebugUnitTest` BUILD SUCCESSFUL (`:domain:test` ran, whole app + libraries compile, one Kotlin warning); `lintDebug` FAILED in `:camera` with one error: `CameraXController.kt:146 WrongConstant` (`setTargetRotation(captureRotation)` with a plain Int). Fix: explicit `when` over the four `Surface.ROTATION_*` constants. Also `@param:StringRes` in `MainActivity.kt` (the KT-73255 warning). NDK build for arm64-v8a, armeabi-v7a and x86_64 succeeded in that run. Not yet seen: lint for `:app`, `assembleDebug`.

## Build 2026.11.26.4 — HighAppVersionCode
Owner's run of 2026.11.26.3: clean OK, `testDebugUnitTest` OK, `lintDebug` FAILED: `app/build.gradle.kts:23 HighAppVersionCode` (versionCode 2026112604, limit about 2.1 billion). Lint otherwise reported 23 warnings and 1 hint; their text was not supplied, so none are claimed fixed. Fix: versionCode `26112604` with the convention in `VERSIONING.md`; no lint rule disabled, no baseline, no suppression. `assembleDebug` has not yet run.

## Build 2026.11.26.5 — APK Integrity Identity
Implemented: `domain/.../integrity/ReleaseIntegrity.kt` (strict manifest parser, statuses), `app/.../ApkIntegrity.kt` (installed APK + signer SHA-256, computed at runtime), About section "PatronHubDevs Release Integrity" (copy buttons, manifest comparison via the system file picker, honest NOT COMPARED state), `scripts/release_integrity.py` (generate / verify), `docs/RELEASE_INTEGRITY.md`.
Tested here: 31 Kotlin checks (parser, statuses, Python-generated manifest parses in Kotlin), 8 Python tests on SIMULATED APKs (hash/manifest logic, tampered file rejected, wrong certificate rejected, invalid APK, missing/invalid manifest, no certificate = never "verified"). A bug found by those tests (versionCode written as text) is fixed.
NOT done / blocked: no signing keystore exists here, so no real signed release APK was built, `apksigner` and `aapt2` were not available, and the About-screen code, copy buttons and file picker have not been compiled or run on a device. Real certificate extraction and "modified real APK rejected" / "APK signed by another certificate rejected" need your signed build.


## Build 2026.11.27 (versionCode 26112701): HDR out-of-memory fix
Root cause and design: `docs/MEMORY_ARCHITECTURE.md`. Changed: `native/imaging/jni/phcie_jni.cpp` (nativeAlloc/nativeFree/counters, posix_memalign for minSdk 26), `NativeHdr.kt` (`NativeBuffers`), `HdrCaptureWorkflow.kt` (`BufferAllocator`, native-backed `FloatBufferPool` with trim/close/peak, inputs freed after fusion), `ImageConversion.kt` (band helpers, source offset), `JpegFrames.kt` (crop-aware, subsampled/scaled single-pass decode, banded float copy), `CameraXFrameSource.kt` (header-size check, scaled decode), `CameraXController.kt` (6 MP `ResolutionFilter`, `frameGeometry` with crop rect, rotation lock), `HdrMemoryBudget.kt` (new, domain), `MemoryProbe.kt` (new), `CaptureCoordinator.kt` (budget before capture, notices, ownership of every exit path, metrics, memory-pressure release), `StudioSession.kt` (banded render, closes pool), `AppContainer.kt` (`onTrimMemory`), `DeviceInfoSection.kt`, About changelog, CI guards, `run_jvm_checks.sh` (workflow suite now runs with `-Xmx96m`).
Behaviour change to check on the phone: on low memory the photo may be smaller than the Settings preset or have fewer frames; the status line says so. `android:largeHeap` is not used.
Device test list: 5-frame 6 MP in 4:3, 16:9, 1:1, Full (portrait and landscape); 20 consecutive captures; rotate / switch tab / background during capture; low-memory (open heavy apps first); compare saved size and orientation with the preview; Settings -> Device -> Memory line after each capture.


## Build 2026.11.27.2 (versionCode 26112702): frame-size mismatch
Field error `frame is 1080x1920 but 1060x1920 was expected`. Cause: build .27 sized the buffers from CameraX's announced crop rectangle (1060 wide) but this device delivers an uncropped 1080-wide JPEG. Fix: `CaptureGeometry.fitFrame` treats the JPEG header as the truth: exact -> as is; larger by <= 10 % per side -> centred crop; otherwise a clear mismatch error (never stretched). `CameraXFrameSource` uses it; tests in `MemoryBudgetTest`. Not run on a device.


## Build 2026.11.27.3 (versionCode 26112703): Gallery -> HDR Studio
Request: the Studio could only edit the last capture; any Gallery photo should open in it.
* A saved photo is an 8-bit tone-mapped JPEG: there is no HDR radiance to recover. `StudioImport` decodes it (sRGB -> linear, banded, memory planned by `HdrMemoryBudget` with 1 frame, scaled with a notice or refused when memory is short) into a `StudioSession` (new `fromSavedPhoto`, `imported = true`). Studio finishing (tone, noise, sharpness, colour) runs on top; compare slider shows file vs edit; "Save as new photo" writes `HDR_<stamp>_edit.jpg`; the original file is never modified.
* Neutral start: measured with the real engine, neutral sliders first brightened a photo (mean level 116 -> 137) because the tone mapper rescales to the image's own brightest area. New optional native parameter `ToneParams::white_level` (C ABI `tone_white_level` appended; JNI float[24], arrays of 23 still accepted; 0 = auto = unchanged behaviour for captures). Saved photos use white 1.0 and no range compression (`FinishOptions.forSavedPhoto`), giving an exact round trip (median diff 0.0000 on the synthetic photo) and `HdrSettings.forImportedPhoto()` neutral controls.
* UI: Gallery viewer "Edit in Studio" (refused while a job runs), then navigates to the Studio; Studio shows an explanatory line for saved photos.
* Verified here: native C++ finish suite 170 checks (clang, ASan+UBSan, TSan; ARM64/ARM32 logs not re-run, no qemu), JVM workflow 163 checks, conversion, budget/neutral-settings checks, Android-source type-check (Compose screens not included). Not run on a device: the gallery button, navigation, decode of real camera/third-party JPEGs (EXIF flips are not handled), Studio rendering of a 6 MP photo.
