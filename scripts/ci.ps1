# Windows CI gate for PatronHubDevs Intelligent HDR Camera. Run from the repo root in PowerShell.
# Writes complete logs and exit codes to build-evidence\. Only this output may promote items in IMPLEMENTATION_STATUS.md.
$ErrorActionPreference = "Continue"
$E = "build-evidence"; New-Item -ItemType Directory -Force $E | Out-Null
Set-Content "$E\summary.txt" ""
$env = @("=== $(Get-Date -Format o)", (java -version 2>&1 | Out-String), (& .\gradlew.bat --version 2>&1 | Out-String),
  "ANDROID_HOME=$env:ANDROID_HOME", "ANDROID_NDK_HOME=$env:ANDROID_NDK_HOME", (git rev-parse HEAD 2>&1 | Out-String),
  (git status --short 2>&1 | Out-String), (adb devices 2>&1 | Out-String))
Set-Content "$E\env.txt" $env
$rc = 0
foreach ($t in "clean","assembleDebug","testDebugUnitTest","lintDebug","assembleRelease") {
  & .\gradlew.bat $t --stacktrace *> "$E\$t.log"
  $code = $LASTEXITCODE
  Add-Content "$E\summary.txt" "$t exit=$code"
  Write-Host "$t exit=$code"
  if ($code -ne 0) { $rc = 1 }
}
exit $rc
