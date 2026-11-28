> **STALE (2026-11-26):** this report describes an earlier revision. Nothing here reflects rev 14, the UI pass or the hardening changes. Regenerate it after the first real `./gradlew` run.

# BUILD_REPORT — PatronHubDevs Intelligent HDR Camera
Date: 2026-11-13 · Revision: 7

## Result: NO APK WAS BUILT
`.\gradlew.bat clean / test / testDebugUnitTest / assembleDebug / assembleRelease` were **not executed** — there is no Gradle project, wrapper, Android SDK, NDK or device in the environment these tools run in, and every Maven host is unreachable.
`app/build/outputs/apk/debug/` and `app/build/outputs/apk/release/` **do not exist**. No APK size, package identity, signature, ABI list or R8 output can be reported because no APK was produced.

## Environment actually inspected (this revision)
| Item | Result |
|---|---|
| OS / repository | Linux sandbox; `/home/claude` is not a git repository; uploads empty; no `/mnt/c`; no `gradlew`, `settings.gradle.kts`, `local.properties` anywhere |
| JDK | OpenJDK 21 **runtime** only (`javac` missing) |
| Gradle / Android SDK / NDK / `adb` / emulator | not installed (`ANDROID_HOME` unset) |
| Maven connectivity | `dl.google.com`, `repo.maven.apache.org`, `plugins.gradle.org`, `services.gradle.org` → HTTP 000 |
| Obtained from GitHub and used | Kotlin 2.2.10 compiler; API-34 `android.jar` (stubs); OpenJDK `jni.h` |
| Obtained from apt/PyPI and used | g++ 13.3, CMake 4.4.4 + Ninja, aarch64-linux-gnu-g++ 13.3, qemu-aarch64 8.2.2 |

## Builds that WERE executed
| Build | Command / script | Result |
|---|---|---|
| PH-CIE native, x86-64 Release | `cmake -G Ninja -DCMAKE_BUILD_TYPE=Release` + build (`native/imaging/verify.sh`) | exit 0, **0 warnings** (`-Wall -Wextra -Wpedantic`) |
| PH-CIE native, ASan+UBSan / TSan | `verify.sh` | build + run exit 0 |
| PH-CIE native, AArch64 static | `aarch64-linux-gnu-g++ -static` | build exit 0; run under **QEMU emulation** |
| JNI shared library, x86-64 (`-fvisibility=hidden`) | `scripts/run_jvm_checks.sh` | exit 0; loaded by a real JVM |
| JNI shared library, AArch64, 16 KB page alignment | `evidence/jni_compile.log` | exit 0; 7 `Java_…` exports; `LOAD align=0x4000` |
| Kotlin bridge + workflow + queue + planner | `kotlinc` 2.2.10 | exit 0 |
| Kotlin Android-framework sources vs `android.jar` API 34 | `kotlinc -cp android.jar` | exit 0 (**type-check only**, never executed, Android lint not run) |

## Rev 13 note
Implements the Phase 1 audit findings (see `REMEDIATION_REV13.md`). Executed: domain pure-logic 32, planner 43, queue 29 checks under kotlinc 2.2.10, 0 failed (addendum 13b fixes F-13 to F-17). **Not executed:** Gradle build, lint, Android-source type-check, device tests, release build - rebuild on the developer's machine is the verification.

## Rev 12 note
Audit of the rev 11 camera path (`CameraXController.kt`, `CameraScreen.kt`); **not compiled or run in the authoring environment (no Android SDK / CameraX jars) - rebuild on the developer's machine is the verification.**
- Bind is now generation-guarded: a callback that arrives after the screen was left or a newer bind started is dropped instead of re-binding a detached preview.
- A 12 s watchdog turns a CameraX provider that never answers into a visible error (previously a silent black preview with "capabilities unavailable"); the Camera tab shows "Starting camera..." while binding and a Retry button on failure.
- Waiting on Camera2 option futures (`applyManualOptions`, `setEvIndex`) is tolerant: timeout, cancellation and execution failure no longer abort an HDR bracket (previously `TimeoutException: Waited 4 seconds` failed the capture on the manual-sensor path).
- Launcher icon replaced (adaptive + monochrome + legacy PNGs), manifest points at `@mipmap/ic_launcher` / `ic_launcher_round`.

## Rev 11 note
The developer built and ran rev 10 on a phone (screenshots). The one blocking runtime defect (main-thread future wait) is fixed in rev 11; the changed file `CameraXController.kt` cannot be compiled in the authoring environment, so a rebuild on the developer's machine is the verification.

## Rev 10 note
The previous revision's five Gradle commands succeeded on the developer's machine (reported). Rev 10 adds `:core:data`, the CameraX controller, six Compose screens, three ABIs and new dependencies; **none of that has been built yet**. Expected first-build issues are listed in README.md ("If the build fails").

## First real Windows run (rev 9) — reported by the developer, not observed by the authoring environment
| Command | Reported result |
|---|---|
| `.\gradlew.bat --stop`, `clean` | **BUILD SUCCESSFUL** (12 s) — project configures with Gradle 9.4.1 + AGP 9.2 |
| `test`, `testDebugUnitTest`, `assembleDebug`, `assembleRelease` | **FAILED** at `:app:{checkDebugAarMetadata,checkReleaseAarMetadata}`: 11 (debug) / 9 (release) Compose 1.12.0 AARs require compileSdk 37; project had 36 |
| `scripts\resolve_versions.ps1`, `scripts\ci.ps1` | blocked by PowerShell execution policy (unsigned script) — not a build defect |
Side effects observed in the log: Build-Tools 36.0.0 and CMake 3.22.1 auto-installed; `:imaging:hdr:configureCMakeDebug[arm64-v8a]` started (outcome not shown because the build aborted on the app task).
**Fix applied (rev 9):** `compileSdk = 37` in `gradle/libs.versions.toml`; README now uses `-ExecutionPolicy Bypass`. Not yet re-run — outcome of the next build is unknown. Still unverified: `:domain:test` execution, NDK/CMake native build, Kotlin compilation of all modules, R8, APK generation.

## Gradle project delivered (rev 8) — authored, not built
`settings.gradle.kts`, root `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, genuine Gradle **9.4.1** wrapper (from the official GitHub tag), build files for `:app`, `:domain`, `:imaging:hdr`, `:camera`, `:core:media`, ABI filter `arm64-v8a`, CMake path to `native/imaging`, R8 keep rules, release signing via git-ignored `keystore.properties` (unsigned release APK without it). Statically validated: TOML parses, all `libs.*` references resolve, module dirs/paths exist, 7 `.kts` files have no syntax errors under the real Kotlin compiler, wrapper launches and targets 9.4.1. Packaged as `patronhub-hdr-camera-gradle-project.zip`. **No Gradle sync or build has ever run.**

## Not verified / blocked (exact blockers)
1. **Gradle + AGP + Kotlin/KSP/Room/Compose/CameraX/WorkManager/LiteRT dependencies**: need Maven Google/Central/Plugin-Portal access. Versions are **not pinned** (only CameraX 1.6.2 is verified, see `docs/M0_VERSION_MATRIX.md`).
2. **Android SDK platform/build-tools, NDK, CMake-for-Android**: absent; `imaging/hdr/build.gradle.kts` is authored but never run; JNI library never packaged into an APK.
3. **R8/ProGuard**: keep rules written (`imaging/hdr/consumer-rules.pro`), never exercised.
4. **Signing**: no keystore configuration exists; no release signing was set up.
5. **Device/emulator**: none; Android ART never ran any code in this project.

## Not implemented (no source exists)
`:app` module, six Compose screens, navigation, CameraX preview/capture adapter, Camera2 manual-control request building, Room database/DAOs, WorkManager worker, gallery UI, sharing, video capture/encoding, LiteRT integration and models, DataStore settings, permission flow. These are **not placeholders in the repo** — they simply do not exist yet.

## Reproduce what was run
```
bash native/imaging/verify.sh
KOTLINC=<kotlinc> ANDROID_JAR=<android.jar API>=33> JNI_INC=<dir with jni.h,jni_md.h> bash scripts/run_jvm_checks.sh
```
Windows (when the toolchain exists): `powershell -File scripts\resolve_versions.ps1`, then `scripts\ci.ps1` (runs the five Gradle commands, writes `build-evidence\`).
