#!/usr/bin/env bash
# One-time build-integrity setup (audit finding F-03). Needs network + the Android SDK; run on a trusted machine, then COMMIT the results.
#  1. pins the Gradle distribution checksum in the wrapper properties (value fetched from services.gradle.org, TLS)
#  2. writes gradle/verification-metadata.xml (SHA-256 for every dependency and plugin, trust-on-first-use: review the diff!)
#  3. writes dependency lockfiles (gradle.lockfile per project)
set -euo pipefail
cd "$(dirname "$0")/.."
V=$(sed -n 's#.*gradle-\(.*\)-bin.zip#\1#p' gradle/wrapper/gradle-wrapper.properties)
SHA=$(curl -fsSL "https://services.gradle.org/distributions/gradle-${V}-bin.zip.sha256" | awk '{print $1}')
[ ${#SHA} -eq 64 ] || { echo "could not read the official checksum"; exit 1; }
grep -q '^distributionSha256Sum=' gradle/wrapper/gradle-wrapper.properties || echo "distributionSha256Sum=${SHA}" >> gradle/wrapper/gradle-wrapper.properties
./gradlew --write-verification-metadata sha256 help testDebugUnitTest assembleDebug assembleRelease lintDebug
./gradlew dependencies --write-locks > /dev/null
echo "Done. Review and commit: gradle/wrapper/gradle-wrapper.properties gradle/verification-metadata.xml **/gradle.lockfile"
echo "Also compare gradle/wrapper/gradle-wrapper.jar with the checksum at https://gradle.org/release-checksums/ (wrapper-validation in CI does this automatically)."
