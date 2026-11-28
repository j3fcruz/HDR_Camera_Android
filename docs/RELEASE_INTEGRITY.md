# PatronHubDevs Release Integrity Standard (v1)

Goal: anyone can check that an APK is the exact file PatronHubDevs published, signed with the publisher's certificate.

## What proves what
| Item | Where it comes from | Proves |
|---|---|---|
| APK SHA-256 | computed from the final SIGNED APK bytes | the file is bit-for-bit the published one |
| Signing certificate SHA-256 | `apksigner verify --print-certs` (build side) / Android's recorded signer (device side) | the file was signed by the expected key |
| Release manifest | JSON next to the APK, published on an official channel that is separate from the APK | the expected values for both of the above |

An APK cannot contain its own hash (the hash would change the file), and an app that displays its own checksum has proved nothing: a tampered build can print any text. So the About screen shows values it computes from the installed file, and verifies them only against a manifest you supply from an independent source.

## Publishing a release (maintainer)
1. `.\gradlew.bat assembleRelease` with `keystore.properties` present (never committed; see `keystore.properties.example`). Without it the release APK is unsigned and must not be published.
2. `python3 scripts/release_integrity.py generate --apk app/build/outputs/apk/release/app-release.apk --out release-manifest.json --channel release`
   Needs `ANDROID_HOME` (for `apksigner`, and `aapt2` to read package and version from the APK). The script refuses to write a manifest when no signing certificate can be determined.
3. Publish the APK and `release-manifest.json` on an official PatronHubDevs channel, and keep the manifest somewhere an attacker who replaces the APK cannot also edit.
4. The manifest holds no secrets: publisher, app name, package ID, version name and code, APK file name, APK SHA-256, signing certificate SHA-256, build time (UTC), channel.

## Verifying (anyone)
- Computer: `python3 scripts/release_integrity.py verify --manifest release-manifest.json --apk app-release.apk`. Exit codes: 0 verified, 2 hash mismatch, 3 signature mismatch, 4 manifest missing, 5 invalid APK, 6 manifest invalid, 7 certificate could not be determined (NOT verified).
- Phone: About → PatronHubDevs Release Integrity → Compare with release manifest. Statuses: VERIFIED, HASH MISMATCH, SIGNATURE MISMATCH, MANIFEST MISSING / INVALID, MANIFEST IS FOR A DIFFERENT APP OR VERSION, INVALID APK. Before a manifest is chosen the status is NOT COMPARED.

## Limits
- Play Store installs are re-signed by Google (Play App Signing) and may be delivered as split APKs, so the on-device hash will not match a manifest of the upload APK. Publish the Play signing certificate fingerprint in the manifest for those installs, or verify the sideload APK.
- Verification is only as strong as the channel the manifest travels on. Debug builds use a local debug key and are never official releases.
- Key rotation: publish a new manifest with the new certificate fingerprint and say so on the official channel; old and new APKs will intentionally differ in signature.
