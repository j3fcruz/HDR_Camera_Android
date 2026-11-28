> **STALE (2026-11-26):** this report describes an earlier revision. Nothing here reflects rev 14, the UI pass or the hardening changes. Regenerate it after the first real `./gradlew` run.

# TEST_REPORT — PatronHubDevs Intelligent HDR Camera
> **Rev 11:** real-device defect reproduced from screenshots (bind timed out waiting on `clearCaptureRequestOptions` on the main thread, shutter stayed disabled). Fix + 8 regression checks in `ManualOptionPlanner` tests (planner suite now 42 checks; JVM total 163). Not yet re-run on the device.
> **Rev 10 summary:** native 317 checks × {Release, ASan/UBSan, TSan, AArch64-QEMU, ARMv7-QEMU, clang}; JVM 155 checks (JNI 15, workflow 40, planner/settings/budget/mapping 34, queue 29, logic 26, conversion 11). Real-device evidence: a screenshot from a Xiaomi 2201117TG (Android 13) showed the app running, the native library loading through JNI on ART and the camera capabilities reading correctly, but the native self-test FAILED (fused radiance 7.3% low). Root cause (reproduced bit-for-bit on the host): periodic image content made "shift 0" and "shift by one period" tie, and the aligner resolved ties by scan order (-8 px). Fixed with a multi-hypothesis search that prefers the smallest shift, an identity-validation step, and sub-pixel border tolerance; the new periodic-content tests fail 30 checks on the old engine. Device re-run pending.
Date: 2026-11-13 · Revision: 7 · All counts are from executed runs; evidence logs are named.

## Summary by level
| Level | Status | Count |
|---|---|---|
| Unit tested (native C++, host x86-64 Release) | PASS | 152 + 165 = **317 checks** (rev 10) |
| Unit tested (native, ASan+UBSan / TSan) | PASS, 0 race warnings | 269 each |
| Unit tested (native, AArch64 under **QEMU emulation**, NEON path executed) | PASS | 269 |
| Integration tested (Kotlin → JNI → native, desktop **HotSpot JVM**, not ART) | PASS | 15 (JNI smoke) + 30 (capture workflow) = **45 checks** |
| Unit tested (Kotlin pure logic: planner, capability policy) | PASS | **26 checks** |
| Unit tested (Kotlin processing-queue state machine) | PASS | **29 checks** (incl. 8 racing threads × 300 jobs claimed exactly once) |
| Type-checked only (Camera2 reader, MediaStore writer vs API-34 `android.jar`) | compiles | 0 executed |
| Instrumentation tested | **NOT DONE** | 0 (no device/emulator) |
| Device tested | **NOT DONE** | 0 |
| Release verified | **NOT DONE** | 0 (no APK) |
| Room / MediaStore / CameraX / Compose / WorkManager tests | **NOT DONE** | code not written or not executable here |

## What the native suites cover (269 checks, `native/imaging/tests/`)
Color/linear conversion, exposure math, bracket planning, MTB + similarity alignment (rotation, sub-pixel; accuracy vs exact ground truth 0.001–0.011 px, ≤0.012°), fusion (3-frame recovery median 0.37% / p95 1.0%), ghost rejection (0.18% vs 28.5% error), tiling/thread bit-determinism, cancellation/progress, C ABI parity, white balance, color matrix incl. NEON-vs-scalar, adaptive denoise (4.0× RMSE reduction, edges preserved), sharpening, tone-mapping controls, finishing pipeline, **in-place == original out-of-place (bit-exact, 5 shapes × 3 radii × 3 thread counts)**, **invalid parameters never modify caller buffers (incl. aliased calls)**, **border integrity with sub-pixel transforms (new)**.

## What the JVM suites cover
- `jvm_jni_smoke.log` (15): real `libphcie_jni.so` via `System.loadLibrary`; fuse accuracy through JNI; thread-count independence; cancellation; undersized/non-direct buffers rejected; zero exposure rejected; finish incl. fully in-place; tonemap; native cancel-handle lifecycle.
- `jvm_workflow.log` (30): capture → fuse → in-place finish with a synthetic camera and the planner. Verifies buffer accounting (4 held during fusion, **1 during finishing**), finishing on the *same* buffer, pool reuse (no new native allocation on run 2), monotone progress, accuracy inside the workflow (fused median 0.37%, p95 1.0%, **worst 2.2% incl. borders**; end-to-end vs ideal pipeline median 0.0003), cancel before/during capture and during native fusion, capture failure/exception, fusion/finish failure, native parameter rejection, config guards, double close/release.
- `jvm_pure_logic.log` (26): bracket planner (incl. honest clipping: +8 EV → achieved +7), capability policy.
- `jvm_queue.log` (29): ordering, backoff/cap, retry exhaustion, cancel semantics, restart recovery, concurrency.

## Defects found by tests this revision (all fixed; none hidden)
1. **Fusion border dropout (engine):** with a harmless sub-pixel transform (dx = 0.0024) the last column sampled just outside the image, the frame was rejected, and the pixel fell back to the clipped reference → **92% error**; the tone mapper then shifted the whole image's scale. Fixed (0.5 px clamped tolerance). Regression test fails with the old behaviour (4 failed checks, border 0.90 vs interior 0.017) and passes with the fix (border ≤ 0.096 legitimately from clamp extrapolation).
2. **Radiance units (integration):** native radiance is per (seconds × ISO/100); raw shutter times scaled the image ×60 and made the denoise noise model exposure-dependent. The workflow now normalises to the median exposure.
3. **Validation order (engine):** invalid sharpen parameters were detected after earlier stages mutated the buffer → validation now precedes any write.
4. Earlier fixes: Kotlin `IntArray.mapNotNull`, framework `ExifInterface` tag name, `1/6`-step EV floating-point threshold.
Test-side corrections (not engine changes): unjustified 1.25× sharpen threshold, wrong luma baseline for halo bound, wrong "too-small EV span" expectation, over-tight border ratio for the extrapolation case. Thresholds for the end-to-end check were **tightened** (0.01 → 0.002).
Logs of failing intermediate runs were not retained.

## Known test gaps
Synthetic data only (8-bit quantization, no sensor noise model, no real captures); no Android runtime; JNI never executed under ART; R8 never run; perceptual quality of tone/denoise/sharpen defaults unvalidated; thread scaling unmeasured (1 core); QEMU proves ARM64 correctness, not speed.
