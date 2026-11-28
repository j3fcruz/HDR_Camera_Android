#!/usr/bin/env bash
# Reproduces every check that does NOT need Gradle/SDK/NDK: JNI on a real JVM, Kotlin vs android.jar, pure-logic tests.
# Env: KOTLINC (path to kotlinc), ANDROID_JAR (an android.jar, API >= 33), JNI_INC (dir with jni.h + jni_md.h), `java` on PATH.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"; N="$ROOT/native/imaging"; PK=com/patronhubdevs/intelligenthdr
DOM="$ROOT/domain/src/main/kotlin/$PK"; DT="$ROOT/domain/src/test/kotlin/$PK"; DR="$ROOT/domain/src/jvmRunners/kotlin"
HDR="$ROOT/imaging/hdr/src/main/kotlin/$PK"; HS="$ROOT/imaging/hdr/src/jvmSmoke"
CAM="$ROOT/camera/src/main/kotlin/$PK"; MED="$ROOT/core/media/src/main/kotlin/$PK"; DAT="$ROOT/core/data/src/main/kotlin/$PK"; APP="$ROOT/app/src/main/kotlin/$PK"
: "${KOTLINC:?set KOTLINC}"; : "${ANDROID_JAR:?set ANDROID_JAR}"; : "${JNI_INC:?set JNI_INC}"
CORO="$(dirname "$KOTLINC")/../lib/kotlinx-coroutines-core-jvm.jar"
E="$ROOT/build-evidence"; mkdir -p "$E"; T=$(mktemp -d); rc=0; KF=(-nowarn)
run() { local name=$1 log=$2; shift 2; { echo "== $name =="; "$@"; echo "exit=$?"; } > "$log" 2>&1; tail -n1 "$log" | grep -q "exit=0" && echo "PASS $name" || { echo "FAIL $name"; rc=1; }; }
kc() { local out=$1; shift; "$KOTLINC" "${KF[@]}" "$@" -d "$out" 2>"$T/kc.err" || { grep -vE "JAVA_HOME|illegal reflective" "$T/kc.err"; return 1; }; }

mapfile -t DOMAIN_ALL < <(find "$ROOT/domain/src/main/kotlin" -name '*.kt' | sort)
g++ -shared -fPIC -fvisibility=hidden -std=c++17 -O2 -pthread -I"$N/include" -I"$JNI_INC" "$N/jni/phcie_jni.cpp" "$N/src/phcie.cpp" "$N/src/finish.cpp" "$N/src/phcie_c.cpp" -o "$T/libphcie_jni.so" || { echo "FAIL native lib"; exit 1; }

kc "$T/jni.jar" -include-runtime "$HDR/imaging/hdr/NativeHdr.kt" "$HS/jni/JniSmoke.kt" || { echo "FAIL kotlinc jni"; rc=1; }
run "JNI smoke on JVM (real libphcie_jni.so)" "$E/jvm_jni_smoke.log" java -Djava.library.path="$T" -jar "$T/jni.jar"

# Type-check ALL non-Compose Kotlin against the real android.jar. CameraX is unavailable offline, so the controller is a signature-only stub.
if kc "$T/android_out" -cp "$ANDROID_JAR:$CORO" "${DOMAIN_ALL[@]}" "$HDR/imaging/hdr/NativeHdr.kt" "$HDR/imaging/hdr/ImageConversion.kt" "$HDR/camera/capture/HdrCaptureWorkflow.kt" \
    "$CAM/camera/capabilities/CameraCapabilityReader.kt" "$CAM/camera/x/JpegFrames.kt" "$CAM/camera/x/CameraXFrameSource.kt" "$ROOT/scripts/stubs/CameraXControllerStub.kt" \
    "$MED/core/media/MediaStoreWriter.kt" "$DAT"/core/data/*.kt "$APP/Mappers.kt" "$APP/MemoryProbe.kt" "$APP/StudioSession.kt" "$APP/StudioImport.kt" "$APP/ImageLoader.kt" "$APP/CaptureCoordinator.kt" "$APP/AppContainer.kt" "$APP/DiagnosticsReport.kt" > "$T/ac.out" 2>&1; then
  { echo "== Kotlin type-check vs android.jar (no execution; CameraX controller stubbed, Compose screens NOT included) =="; echo "exit=0"; } > "$E/android_src_compile.log"; echo "PASS android sources type-check vs android.jar"
else { echo "== Kotlin type-check =="; cat "$T/ac.out"; echo "exit=1"; } > "$E/android_src_compile.log"; echo "FAIL android sources type-check"; rc=1; fi

kc "$T/pure.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/PureLogicTest.kt" "$DR/PureLogicMain.kt" || { echo "FAIL kotlinc pure"; rc=1; }
run "pure-logic JVM tests" "$E/jvm_pure_logic.log" java -jar "$T/pure.jar"
kc "$T/queue.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/QueueTest.kt" "$DR/QueueMain.kt" || { echo "FAIL kotlinc queue"; rc=1; }
run "processing-queue JVM tests (state machine, 8-thread claim race)" "$E/jvm_queue.log" java -jar "$T/queue.jar"
kc "$T/integrity.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/IntegrityTest.kt" "$DR/IntegrityMain.kt" || { echo "FAIL kotlinc integrity"; rc=1; }
( cd "$ROOT" && run "release integrity JVM tests (manifest parser, statuses)" "$E/jvm_integrity.log" java -jar "$T/integrity.jar" )
kc "$T/about.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/AboutTest.kt" "$DR/AboutMain.kt" || { echo "FAIL kotlinc about"; rc=1; }
( cd "$ROOT" && run "about screen data JVM tests (identity, HTTPS links, version-to-changelog mapping)" "$E/jvm_about.log" java -jar "$T/about.jar" )
kc "$T/membudget.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/MemoryBudgetTest.kt" "$DR/MemoryBudgetMain.kt" || { echo "FAIL kotlinc memory budget"; rc=1; }
run "HDR memory budget JVM tests (root-cause arithmetic, 3/5 frames at 2/6 MP, ratios, fallbacks, 576-case grid)" "$E/jvm_memory_budget.log" java -jar "$T/membudget.jar"
kc "$T/planner.jar" -include-runtime "${DOMAIN_ALL[@]}" "$DT/PlannerTest.kt" "$DR/PlannerMain.kt" || { echo "FAIL kotlinc planner"; rc=1; }
run "capture planner / settings / budget / manual mapping JVM tests" "$E/jvm_planner.log" java -jar "$T/planner.jar"
kc "$T/conv.jar" -include-runtime "$HDR/imaging/hdr/ImageConversion.kt" "$HS/conversion/ConversionTest.kt" || { echo "FAIL kotlinc conversion"; rc=1; }
run "image conversion JVM tests" "$E/jvm_conversion.log" java -jar "$T/conv.jar"
kc "$T/wf.jar" -include-runtime "$HDR/imaging/hdr/NativeHdr.kt" "$HDR/imaging/hdr/ImageConversion.kt" "$DOM/camera/capture/BracketPlanner.kt" "$HDR/camera/capture/HdrCaptureWorkflow.kt" "$HS/workflow/WorkflowTest.kt" || { echo "FAIL kotlinc workflow"; rc=1; }
run "capture workflow JVM tests (real native engine via JNI)" "$E/jvm_workflow.log" java -Xmx96m -Djava.library.path="$T" -jar "$T/wf.jar"
rm -rf "$T"; echo "run_jvm_checks rc=$rc"; exit $rc
