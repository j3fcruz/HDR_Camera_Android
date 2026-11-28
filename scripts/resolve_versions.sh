#!/usr/bin/env bash
# Prints the latest STABLE version per artifact from Google Maven / Maven Central.
# Run on a networked machine. Candidate list only; still check compatibility notes.
set -euo pipefail
G=https://dl.google.com/dl/android/maven2
C=https://repo.maven.apache.org/maven2
latest() {
  curl -fsS "$1/$2/$3/maven-metadata.xml" | python3 -c '
import sys,re,xml.etree.ElementTree as ET
v=[e.text for e in ET.parse(sys.stdin).getroot().iter("version")]
st=[x for x in v if not re.search(r"(alpha|beta|rc|dev|snapshot|eap)",x,re.I)]
print(st[-1] if st else "NONE")'
}
row() { printf "%-52s %s\n" "$2/$3" "$(latest "$1" "$2" "$3" 2>/dev/null || echo FETCH_FAILED)"; }
row $G com/android/tools/build gradle
row $G androidx/camera camera-core
row $G androidx/room room-runtime
row $G androidx/compose/bom bom
row $G androidx/media3 media3-transformer
row $G androidx/work work-runtime-ktx
row $G androidx/datastore datastore-preferences
row $G com/google/ai/edge/litert litert
row $C org/jetbrains/kotlin kotlin-gradle-plugin
row $C com/google/devtools/ksp symbol-processing-gradle-plugin
row $C org/jetbrains/kotlinx kotlinx-coroutines-android
