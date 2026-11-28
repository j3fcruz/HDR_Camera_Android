#!/usr/bin/env bash
# Reproducible host verification for PH-CIE. Writes evidence/*.log. Requires: g++, cmake, ninja; optional:
# aarch64-linux-gnu-g++ + qemu-aarch64 (ARM64 + NEON run). Exit code != 0 if any executed stage fails.
set -u
cd "$(dirname "$0")"; E=evidence; mkdir -p "$E"; rc=0
SRC="src/phcie.cpp src/finish.cpp src/phcie_c.cpp"; INC="-Iinclude -pthread -std=c++17"
stage() { # name logfile cmd...
  local name=$1 log=$2; shift 2; { echo "== $name =="; "$@"; echo "exit=$?"; } > "$log" 2>&1; tail -n1 "$log" | grep -q "exit=0" || { echo "FAILED: $name"; rc=1; }; }

B=$(mktemp -d)
{ echo "== x86-64 Release (CMake+Ninja, -Wall -Wextra -Wpedantic) =="; g++ --version | head -1; cmake --version | head -1
  cmake -S . -B "$B" -G Ninja -DCMAKE_BUILD_TYPE=Release >/dev/null 2>&1; echo "configure exit=$?"
  cmake --build "$B" > "$B/b.log" 2>&1; echo "build exit=$? warnings=$(grep -ci warning "$B/b.log")"
  ctest --test-dir "$B" --output-on-failure 2>&1 | tail -6; ctest --test-dir "$B" >/dev/null 2>&1; echo "ctest exit=$?"; } > $E/release.log 2>&1
tail -n1 $E/release.log | grep -q "exit=0" || { echo "FAILED: release"; rc=1; }

for t in test_phcie test_finish; do
  g++ $INC -g -O1 -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer -Wall -Wextra -Wpedantic $SRC tests/$t.cpp -o "$B/san_$t" 2> "$B/san_$t.err"
  { echo "== ASan+UBSan $t =="; echo "build exit=$?"; "$B/san_$t" | tail -n1; "$B/san_$t" >/dev/null 2>&1; echo "exit=$?"; } > $E/sanitizers_$t.log 2>&1
  tail -n1 $E/sanitizers_$t.log | grep -q "exit=0" || { echo "FAILED: ASan/UBSan $t"; rc=1; }
  g++ $INC -g -O1 -fsanitize=thread -Wall -Wextra $SRC tests/$t.cpp -o "$B/tsan_$t" 2>/dev/null
  { echo "== TSan $t =="; "$B/tsan_$t" > "$B/tsan_$t.out" 2>&1; echo "run exit=$?"; tail -n1 "$B/tsan_$t.out"; echo "race warnings: $(grep -c 'WARNING: ThreadSanitizer' "$B/tsan_$t.out")"; echo "exit=$(grep -c 'WARNING: ThreadSanitizer' "$B/tsan_$t.out" | sed 's/[1-9][0-9]*/1/')"; } > $E/tsan_$t.log 2>&1
  tail -n1 $E/tsan_$t.log | grep -q "exit=0" || { echo "FAILED: TSan $t"; rc=1; }
done

if command -v aarch64-linux-gnu-g++ >/dev/null && command -v qemu-aarch64 >/dev/null; then
  for t in test_phcie test_finish; do
    aarch64-linux-gnu-g++ $INC -O2 -static -Wall -Wextra -Wpedantic $SRC tests/$t.cpp -o "$B/a64_$t" 2> "$B/a64_$t.err"; b=$?
    { echo "== AArch64 (static, qemu-user emulation) $t =="; echo "build exit=$b"; qemu-aarch64 "$B/a64_$t" > "$B/a64_$t.out" 2>&1; r=$?
      grep -E "neon_enabled|checks|FAIL" "$B/a64_$t.out"; echo "exit=$r"; } > $E/arm64_$t.log 2>&1
    tail -n1 $E/arm64_$t.log | grep -q "exit=0" || { echo "FAILED: arm64 $t"; rc=1; }
  done
  aarch64-linux-gnu-g++ -std=c++17 -O2 -Iinclude -c src/finish.cpp -o "$B/f.o" && echo "NEON ld3/st3 in aarch64 object: $(aarch64-linux-gnu-objdump -d "$B/f.o" | grep -cE '\bld3\b|\bst3\b')" >> $E/arm64_test_finish.log
else echo "SKIPPED: aarch64 toolchain/qemu not installed"; fi
if command -v arm-linux-gnueabihf-g++ >/dev/null && command -v qemu-arm >/dev/null; then
  for t in test_phcie test_finish; do
    arm-linux-gnueabihf-g++ $INC -O2 -mfpu=neon -mfloat-abi=hard -static -Wall -Wextra -Wpedantic $SRC tests/$t.cpp -o "$B/a32_$t" 2> "$B/a32_$t.err"; b=$?
    { echo "== ARMv7 hard-float + NEON (armeabi-v7a), static, qemu-user emulation $t =="; echo "build exit=$b"; qemu-arm "$B/a32_$t" > "$B/a32_$t.out" 2>&1; r=$?
      grep -E "neon_enabled|checks|FAIL" "$B/a32_$t.out"; echo "exit=$r"; } > $E/arm32_$t.log 2>&1
    tail -n1 $E/arm32_$t.log | grep -q "exit=0" || { echo "FAILED: arm32 $t"; rc=1; }
  done
fi
if command -v clang++ >/dev/null; then
  for t in test_phcie test_finish; do
    clang++ $INC -O2 -Wall -Wextra -Wpedantic $SRC tests/$t.cpp -o "$B/cl_$t" 2> "$B/cl_$t.err"; b=$?
    { echo "== clang $(clang++ --version | head -1) x86-64 $t =="; echo "build exit=$b warnings=$(grep -c 'warning:' "$B/cl_$t.err")"; "$B/cl_$t" > "$B/cl_$t.out" 2>&1; r=$?; grep -E "checks|FAIL" "$B/cl_$t.out"; echo "exit=$r"; } > $E/clang_$t.log 2>&1
    tail -n1 $E/clang_$t.log | grep -q "exit=0" || { echo "FAILED: clang $t"; rc=1; }
  done
fi
rm -rf "$B"; echo "verify rc=$rc"; exit $rc
