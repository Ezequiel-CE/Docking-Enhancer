# Builds the e2e harness and pushes it to the connected device.
#
# The suite runs ON the handheld (it needs the real evdev stack and the real PServerBinder), so both
# the synthetic gamepad and the runner have to live there. Everything lands in /data/local/tmp,
# which `shell` owns and can execute from.

$ErrorActionPreference = "Stop"

$SkillRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
$Source = Join-Path $SkillRoot "scripts/vgamepad.c"
$OutDir = Join-Path $SkillRoot "build"
$Output = Join-Path $OutDir "vgamepad"
$Runner = Join-Path $SkillRoot "scripts/e2e.sh"
$Latency = Join-Path $SkillRoot "scripts/latency.sh"

# The NDK: ANDROID_NDK_HOME when set, otherwise the newest one Android Studio installed. Compared as
# versions, not strings, so 100.x would still beat 99.x.
if (-not $env:ANDROID_NDK_HOME) {
    $Candidate = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -as [version] } |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1
    if ($null -eq $Candidate) {
        throw "ANDROID_NDK_HOME is not set and no NDK was found under $env:LOCALAPPDATA\Android\Sdk\ndk"
    }
    $env:ANDROID_NDK_HOME = $Candidate.FullName
    Write-Host "Using NDK $($Candidate.Name)"
}

$Clang = Join-Path $env:ANDROID_NDK_HOME "toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android23-clang.cmd"
if (-not (Test-Path $Clang)) {
    throw "Could not find clang at $Clang"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
& $Clang -O2 -Wall -Wextra -std=c11 -D_GNU_SOURCE $Source -o $Output
if ($LASTEXITCODE -ne 0) {
    throw "vgamepad build failed with exit code $LASTEXITCODE"
}
# vhid plugs a virtual HID pad in through uhid; hidrec records a real one into the profile vhid reads.
$Scripts = Join-Path $SkillRoot "scripts"
& $Clang -O2 -Wall -Wextra -std=c11 -D_GNU_SOURCE (Join-Path $Scripts "vhid.c") -o (Join-Path $OutDir "vhid")
if ($LASTEXITCODE -ne 0) {
    throw "vhid build failed with exit code $LASTEXITCODE"
}
& $Clang -O2 -Wall -Wextra -std=c11 -D_GNU_SOURCE (Join-Path $Scripts "hidrec.c") (Join-Path $Scripts "hidrec_parse.c") -o (Join-Path $OutDir "hidrec")
if ($LASTEXITCODE -ne 0) {
    throw "hidrec build failed with exit code $LASTEXITCODE"
}

# The screen the tests press into: a jar for app_process, so nothing is installed.
$Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$BuildTools = Get-ChildItem "$Sdk\build-tools" -Directory | Where-Object { $_.Name -as [version] } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
$AndroidJar = Join-Path $Sdk "platforms/android-35/android.jar"
$Classes = Join-Path $OutDir "neutral-classes"
$Javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin/javac" } else { "javac" }
New-Item -ItemType Directory -Force -Path $Classes | Out-Null
Get-ChildItem $Classes -Filter *.class | Remove-Item
& $Javac -nowarn --release 11 -classpath $AndroidJar -d $Classes (Join-Path $Scripts "NeutralScreen.java")
if ($LASTEXITCODE -ne 0) {
    throw "NeutralScreen build failed with exit code $LASTEXITCODE"
}
& (Join-Path $BuildTools.FullName "d8.bat") --min-api 28 --lib $AndroidJar --output (Join-Path $OutDir "neutral.jar") (Get-ChildItem $Classes -Filter *.class).FullName
if ($LASTEXITCODE -ne 0) {
    throw "NeutralScreen dex failed with exit code $LASTEXITCODE"
}

# adb reports progress on stderr even when it succeeds. With $ErrorActionPreference = "Stop",
# Windows PowerShell 5.1 turns that stderr into a terminating error whenever it is captured (any
# host but a plain console), so the first push "failed" and the rest never ran. Judge adb by its
# exit code instead, and show its output only when it really failed.
function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$AdbArgs)
    $Previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $Out = & adb @AdbArgs 2>&1
    } finally {
        $ErrorActionPreference = $Previous
    }
    if ($LASTEXITCODE -ne 0) {
        $Out | ForEach-Object { Write-Host $_ }
        throw "adb $($AdbArgs -join ' ') failed with exit code $LASTEXITCODE"
    }
}

Invoke-Adb push $Output /data/local/tmp/vgamepad
Invoke-Adb push $Runner /data/local/tmp/e2e.sh
Invoke-Adb push $Latency /data/local/tmp/latency.sh
Invoke-Adb push (Join-Path $OutDir "vhid") /data/local/tmp/vhid
Invoke-Adb push (Join-Path $OutDir "hidrec") /data/local/tmp/hidrec
Invoke-Adb push (Join-Path $SkillRoot "scripts/pads.sh") /data/local/tmp/pads.sh
Invoke-Adb push (Join-Path $SkillRoot "scripts/app.sh") /data/local/tmp/app.sh
Invoke-Adb push (Join-Path $SkillRoot "scripts/vhid-lib.sh") /data/local/tmp/vhid-lib.sh
Invoke-Adb push (Join-Path $SkillRoot "scripts/guard-lib.sh") /data/local/tmp/guard-lib.sh
Invoke-Adb push (Join-Path $OutDir "neutral.jar") /data/local/tmp/neutral.jar
Invoke-Adb shell rm -rf /data/local/tmp/e2e-profiles
Invoke-Adb push (Join-Path $SkillRoot "profiles") /data/local/tmp/e2e-profiles
Invoke-Adb shell chmod 755 /data/local/tmp/vgamepad /data/local/tmp/vhid /data/local/tmp/hidrec /data/local/tmp/pads.sh /data/local/tmp/app.sh /data/local/tmp/e2e.sh /data/local/tmp/latency.sh

Write-Host "Harness ready on device: /data/local/tmp/{vgamepad,vhid,hidrec,pads.sh,app.sh,e2e.sh,latency.sh,e2e-profiles}"
