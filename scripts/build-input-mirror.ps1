$ErrorActionPreference = "Stop"

$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$NativeDir = Join-Path $Root "android/app/src/main/native"
# Every .c in the directory: the daemon is one binary split across a few translation units, so
# adding a module means dropping a file in, not editing this script.
$Sources = @(Get-ChildItem -Path $NativeDir -Filter *.c | ForEach-Object { $_.FullName })
if ($Sources.Count -eq 0) {
    throw "No .c sources found in $NativeDir"
}
$AssetDir = Join-Path $Root "android/app/src/main/assets/input_mirror"
$Output = Join-Path $AssetDir "input_mirror"
. (Join-Path $PSScriptRoot "source-hash.ps1")
# Taken before compiling: an edit made meanwhile must read as not built.
$SourceHash = Get-InputMirrorSourceHash $Root

if (-not $env:ANDROID_NDK_HOME) {
    $Candidate = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory -ErrorAction SilentlyContinue |
        Sort-Object { try { [version]$_.Name } catch { [version]"0.0" } } -Descending | Select-Object -First 1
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

New-Item -ItemType Directory -Force -Path $AssetDir | Out-Null

# SDL3 and the libraries it needs, built (or found up to date) out of third-party/sdl.
& (Join-Path $PSScriptRoot "build-sdl-deps.ps1")
$Deps = Join-Path $Root "android/app/build/sdl-deps"
# libudev is whole-archive: nothing in our code calls it, SDL looks its symbols up at run time with
# dlsym, and --export-dynamic is what makes them visible to that lookup.
$Link = @(
    "-I$Deps/include",
    "-Wl,--gc-sections", "-Wl,-s", "-Wl,--export-dynamic",
    "$Deps/lib/libSDL3.a", "$Deps/lib/libusb-1.0.a",
    "-Wl,--whole-archive", "$Deps/lib/libudev.a", "-Wl,--no-whole-archive",
    "-llog", "-ldl", "-lm"
)

# -Werror because the artifact this produces is COMMITTED: a warning introduced in a change is
# invisible to anyone who doesn't happen to run this script, so the build has to be the thing that
# refuses. The hardening flags are not optional for a process that runs as root holding an exclusive
# grab on the user's controller — stack canaries, fortified libc calls, and a relocation table that
# is read-only by the time main() starts.
$CFlags = @(
    "-O3", "-Wall", "-Wextra", "-Werror", "-std=c11", "-D_GNU_SOURCE",
    "-D_FORTIFY_SOURCE=2",
    "-fstack-protector-strong",
    "-fPIE",
    "-Wl,-pie",
    "-Wl,-z,relro",
    "-Wl,-z,now",
    "-Wl,-z,noexecstack"
)

& $Clang @CFlags @Sources @Link -o $Output
if ($LASTEXITCODE -ne 0) {
    throw "NDK build failed with exit code $LASTEXITCODE"
}

# Recorded next to the binary so a reviewer can tell at a glance whether the committed artifact is
# the one these sources produce. Checked by scripts/check-input-mirror-sync.ps1.
$Hash = (Get-FileHash -Algorithm SHA256 -Path $Output).Hash.ToLower()
Set-Content -Path "$Output.sha256" -Value $Hash -Encoding ascii -NoNewline
Set-Content -Path "$Output.sources.sha256" -Value $SourceHash -Encoding ascii -NoNewline

Write-Host "Built $Output"
Write-Host "  sha256 $Hash"
Write-Host ("  size   {0:N0} bytes" -f (Get-Item $Output).Length)
