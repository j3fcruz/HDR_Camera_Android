# Prints latest STABLE versions from Google Maven / Maven Central / Gradle. Candidate list only.
$G="https://dl.google.com/dl/android/maven2"; $C="https://repo.maven.apache.org/maven2"
function Latest($base,$path) {
  try { [xml]$x = (Invoke-WebRequest "$base/$path/maven-metadata.xml" -UseBasicParsing).Content
    $v = $x.metadata.versioning.versions.version | Where-Object { $_ -notmatch '(alpha|beta|rc|dev|snapshot|eap)' }
    $v | Select-Object -Last 1 } catch { "FETCH_FAILED" }
}
$items = @(
 @($G,"com/android/tools/build/gradle"), @($G,"androidx/camera/camera-core"),
 @($G,"androidx/room/room-runtime"), @($G,"androidx/room3/room3-runtime"),
 @($G,"androidx/compose/bom"), @($G,"androidx/navigation/navigation-compose"),
 @($G,"androidx/lifecycle/lifecycle-runtime-ktx"), @($G,"androidx/datastore/datastore-preferences"),
 @($G,"androidx/work/work-runtime-ktx"), @($G,"androidx/media3/media3-transformer"),
 @($G,"com/google/ai/edge/litert/litert"),
 @($C,"org/jetbrains/kotlin/kotlin-gradle-plugin"), @($C,"com/google/devtools/ksp/symbol-processing-gradle-plugin"),
 @($C,"org/jetbrains/kotlinx/kotlinx-coroutines-android"))
foreach ($i in $items) { "{0,-62} {1}" -f $i[1], (Latest $i[0] $i[1]) }
(Invoke-RestMethod "https://services.gradle.org/versions/current").version | ForEach-Object { "gradle (current) $_" }
