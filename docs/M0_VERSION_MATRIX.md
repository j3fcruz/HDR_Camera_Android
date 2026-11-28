# M0 Version Matrix (provenance-tracked) — revision 2, 2026-11-11
Rule: VERIFIED = read from an official page this session. PARTIAL = official source seen but exact latest/compat not confirmed. UNRESOLVED = not read.
Maven metadata could NOT be queried (no egress). `scripts/resolve_versions.sh` must be run on a networked machine to confirm exact latest artifacts before pinning. **No version below is pinned yet.**

| Component | Finding | Status | Source |
|---|---|---|---|
| CameraX (all artifacts) | 1.6.2 stable; 1.7.0-alpha03 exists (do not use) | VERIFIED | developer.android.com/jetpack/androidx/releases/camera |
| AGP | 9.0.1 (Jan 2026) and 9.2.0 (Apr 2026) release notes read; AGP 9.4 is referenced by Google docs, so 9.2 is NOT the newest. Exact latest stable unresolved | PARTIAL | developer.android.com/build/releases/agp-9-0-0-release-notes, agp-9-2-0-release-notes |
| Gradle | AGP 9.0 min 9.1.0; AGP 9.2 min/default 9.4.1; AGP 9.4 requirement not read | PARTIAL | same pages |
| JDK | 17 minimum for AGP 9.0 | VERIFIED | agp-9-0-0 notes |
| Build Tools | 36.0.0 min for AGP 9.0 | PARTIAL | agp-9-0-0 notes |
| NDK | AGP 9.0 default r28c (28.2.13676358); LiteRT min r26a. Pin explicitly | PARTIAL | agp-9-0-0 notes; LiteRT docs |
| Kotlin / KGP | AGP 9 has built-in Kotlin, runtime dep KGP 2.2.10 minimum; `org.jetbrains.kotlin.android` must not be applied; KGP below 2.2.10 is auto-upgraded; downgrade only by opting out of built-in Kotlin (floor KGP 2.0.0) | VERIFIED (rules); exact KGP to pin UNRESOLVED | developer.android.com/r/tools/built-in-kotlin |
| KSP | KSP below 2.2.10-2.0.2 is auto-upgraded by AGP 9; higher KSP needs strict-version override in root buildscript. Exact version UNRESOLVED | PARTIAL | agp-9-0-0 notes |
| Room 2.x (`androidx.room`) | 2.8.5 shown in docs snippet; exact latest 2.x unconfirmed. KSP supported, Kotlin codegen default since 2.7.0 | PARTIAL | developer.android.com/jetpack/androidx/releases/room |
| Room 3.x (`androidx.room3`) | 3.0.0 stable 2026-07-01; 3.0.3 released 2026-09-09; 3.1.0-alpha01 exists. New package/artifacts (`room3-runtime`, `room3-compiler`, plugin `androidx.room3`), KSP-only, Kotlin codegen only, coroutine-only API, no SupportSQLite unless `room3-sqlite-wrapper` | VERIFIED (existence/API shape); exact latest stable UNCONFIRMED | developer.android.com/jetpack/androidx/releases/room3 |
| Compose libraries | Stable group 1.12.1 (2026-10-21); material3 stable 1.4.0 (1.5.0-beta02 exists). BOM `2026.08.00` is a known valid stable BOM; the BOM matching 1.12.1 is UNRESOLVED | PARTIAL | developer.android.com/jetpack/androidx/releases/compose |
| Compose compiler | Kotlin plugin `org.jetbrains.kotlin.plugin.compose`, versioned with Kotlin (not in BOM) | VERIFIED | developer.android.com/develop/ui/compose/bom |
| LiteRT | 2.3.2 listed "Latest" (2026-10-26); docs quickstart shows 2.3.0 and optional `litert-gpu`; minSdk 23; NDK r26a+; NPU Qualcomm/MediaTek only | PARTIAL | developers.google.com/edge/litert/android |
| Media3, WorkManager, DataStore, Navigation, Coroutines, Lifecycle | not read | UNRESOLVED | none |
| OpenCV, CMake | not read (M5+ concern) | UNRESOLVED | none |

## Open decisions (need a real minimal build; none can be decided from docs alone)
1. **AGP 9.x vs 8.x.** Evidence needed: minimal app module + KSP + Room compiling under (a) AGP 9.x built-in Kotlin, (b) AGP 9.x with `android.builtInKotlin=false`/`newDsl=false` opt-outs only if required, (c) latest stable AGP 8.x. Select the newest configuration that passes `assembleDebug`, `testDebugUnitTest`, `lintDebug`. Not yet run.
2. **Room 2.8.x vs Room 3.x.** Room 3 is stable but a new major with a package change and KSP-only; Room 2.8.x is the conservative line. Decide after the minimal build; do not mix.
3. **Compose BOM exact version**, and Kotlin/KSP exact pair, after `resolve_versions.sh` output.

## Decisions already forced by verified facts
- Do not apply `kotlin-android` under AGP 9; use `org.jetbrains.kotlin.plugin.compose` for Compose.
- minSdk 26 satisfies CameraX and LiteRT (23).
- NPU is opportunistic; GPU/CPU are baseline.
- All CameraX artifacts pinned together at 1.6.2.
