# Versioning

| Field | Rule | Example |
|---|---|---|
| `versionName` | `yyyy.MM.dd` for the first build of a day, `yyyy.MM.dd.n` for build n of that day (n >= 2) | `2026.11.26.4` |
| `versionCode` | `yyMMdd * 100 + n` (n = build of the day, 1 for the unsuffixed name) | `26112604` |
| zip name | `patronhub-hdr-camera-<versionName>.zip` | `patronhub-hdr-camera-2026.11.26.4.zip` |

Why: the earlier scheme `yyyyMMdd * 100 + n` produced 2,026,112,604, which Android lint rejects (`HighAppVersionCode`, limit about 2.1 billion; hard maximum 2,147,483,647). The new scheme is about 26 million today and stays below 100 million until the year 2100. It must only ever increase; two builds on one day need different n.

Guards: `domain/src/test/.../AboutTest.kt` fails if `versionCode` does not follow this rule for the current `versionName`, or if `versionName` has no entry in `Changelog` (`domain/.../about/About.kt`).

History: no build was ever published to a store from this project. The builds 2026.11.21 to 2026.11.26.3 used the old scheme (largest 2026112604). Because the new codes are lower, a phone that has one of those debug builds installed refuses the install ("downgrade"). Uninstall the old build first, or install with `adb install -r -d app-debug.apk`. App data is only settings and a job log; photos in Pictures are kept. Before the first store release, pick the code from this scheme and never go lower again.
