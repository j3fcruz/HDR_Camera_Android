#!/usr/bin/env bash
# CI-ready gate. Produces build-evidence/ (the only accepted proof for IMPLEMENTATION_STATUS.md).
set -uo pipefail
cd "$(dirname "$0")/.."
E=build-evidence; mkdir -p "$E"; : > "$E/summary.txt"
{ date -u; java -version 2>&1; ./gradlew --version; echo "NDK=${ANDROID_NDK_HOME:-unset} SDK=${ANDROID_HOME:-unset}"; git rev-parse HEAD 2>/dev/null; } > "$E/env.txt" 2>&1
rc=0
for t in clean assembleDebug testDebugUnitTest lintDebug assembleRelease; do
  ./gradlew "$t" --stacktrace > "$E/$t.log" 2>&1; s=$?
  echo "$t exit=$s" | tee -a "$E/summary.txt"; [ $s -ne 0 ] && rc=1
done
exit $rc
