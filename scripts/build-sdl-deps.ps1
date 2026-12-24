# Build the controller driver layer the daemon links statically: SDL3, libusb and libudev-zero.
#
# Versions, download URLs and SHA-256 sums live in third-party/sdl/VERSIONS; patches to them in
# third-party/sdl/patches. Archives are cached under %LOCALAPPDATA%\docking-enhancer\sdl-cache and
# refused when their hash differs. Output goes to android/app/build/sdl-deps (ignored):
#   lib/libSDL3.a  lib/libusb-1.0.a  lib/libudev.a  include/
# Skipped when the output was built from exactly what decides it now; -Force rebuilds.
param([switch]$Force)

$ErrorActionPreference = "Stop"

$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$DepsDir = Join-Path $Root "third-party/sdl"
$Out = Join-Path $Root "android/app/build/sdl-deps"
$Lib = Join-Path $Out "lib"
$Include = Join-Path $Out "include"
$Src = Join-Path $Out "src"
$Cache = Join-Path $env:LOCALAPPDATA "docking-enhancer/sdl-cache"

. (Join-Path $PSScriptRoot "source-hash.ps1")
$Inputs = @(Get-ChildItem -Path $DepsDir -Recurse -File) + @(Get-Item $PSCommandPath)
$InputHash = Get-SourceHash $Root ($Inputs | ForEach-Object { $_.FullName })
$Stamp = Join-Path $Out "built.stamp"
if (-not $Force -and (Test-Path $Stamp) -and (Get-Content $Stamp -Raw).Trim() -eq $InputHash) {
    Write-Host "SDL deps up to date in $Out"
    return
}

if (-not $env:ANDROID_NDK_HOME) {
    $Candidate = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory -ErrorAction SilentlyContinue |
        Sort-Object { try { [version]$_.Name } catch { [version]"0.0" } } -Descending | Select-Object -First 1
    if ($null -eq $Candidate) {
        throw "ANDROID_NDK_HOME is not set and no NDK was found under $env:LOCALAPPDATA\Android\Sdk\ndk"
    }
    $env:ANDROID_NDK_HOME = $Candidate.FullName
}
$Toolchain = Join-Path $env:ANDROID_NDK_HOME "toolchains/llvm/prebuilt/windows-x86_64"
$Clang = Join-Path $Toolchain "bin/clang.exe"
$Ar = Join-Path $Toolchain "bin/llvm-ar.exe"
$CMakeDir = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\cmake" -Directory -ErrorAction SilentlyContinue |
    Sort-Object { try { [version]$_.Name } catch { [version]"0.0" } } -Descending | Select-Object -First 1
if ($null -eq $CMakeDir) {
    throw "No CMake found under $env:LOCALAPPDATA\Android\Sdk\cmake (install it from the SDK Manager)"
}
$CMake = Join-Path $CMakeDir.FullName "bin/cmake.exe"
$Ninja = Join-Path $CMakeDir.FullName "bin/ninja.exe"
$Target = @("--target=aarch64-linux-android23", "--sysroot=$Toolchain/sysroot")

# --- fetch -----------------------------------------------------------------------------------------
$Deps = @{}
foreach ($line in Get-Content (Join-Path $DepsDir "VERSIONS")) {
    if ($line -match '^\s*(#|$)') { continue }
    $f = $line -split "`t"
    $Deps[$f[0]] = @{ Url = $f[1]; Sha = $f[2].ToLower(); Dir = $f[3] }
}
New-Item -ItemType Directory -Force -Path $Cache, $Lib, $Include | Out-Null
if (Test-Path $Src) { Remove-Item -Recurse -Force $Src }
New-Item -ItemType Directory -Force -Path $Src | Out-Null

foreach ($name in $Deps.Keys) {
    $d = $Deps[$name]
    $archive = Join-Path $Cache ([IO.Path]::GetFileName($d.Url))
    if (-not (Test-Path $archive)) {
        Write-Host "Downloading $($d.Url)"
        Invoke-WebRequest -Uri $d.Url -OutFile $archive -UseBasicParsing
    }
    $actual = (Get-FileHash -Algorithm SHA256 -Path $archive).Hash.ToLower()
    if ($actual -ne $d.Sha) {
        Remove-Item $archive
        throw "$name archive hash mismatch: expected $($d.Sha), got $actual (the cached copy was removed)"
    }
    # Each archive into its own empty directory: downloaded content never lands beside our scripts.
    $dest = Join-Path $Src $name
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    # Windows' own tar by path: from Git Bash, a bare tar.exe is GNU tar, which takes "C:" for a host.
    & "$env:SystemRoot\System32\tar.exe" -xf $archive -C $dest
    if ($LASTEXITCODE -ne 0) { throw "Could not extract $archive" }
    $d.Path = Join-Path $dest $d.Dir
}

# The sources sit inside this repo's build directory, where git would apply a patch relative to the
# repo and silently skip it. The ceiling keeps git from finding the repo at all.
$env:GIT_CEILING_DIRECTORIES = $Src
foreach ($patch in Get-ChildItem (Join-Path $DepsDir "patches") -Filter "sdl-*.patch") {
    & git -C $Deps["sdl"].Path apply --whitespace=nowarn $patch.FullName
    if ($LASTEXITCODE -ne 0) { throw "Patch $($patch.Name) does not apply" }
}
if (-not (Select-String -Quiet -Path (Join-Path $Deps["sdl"].Path "include/SDL3/SDL_platform_defines.h") -Pattern "SDL_ANDROID_AS_LINUX")) {
    throw "The SDL patch did not take"
}

function Build-Static([string]$Name, [string]$Dir, [string[]]$Files, [string[]]$Flags, [string]$Output) {
    $objDir = Join-Path $Out "obj/$Name"
    New-Item -ItemType Directory -Force -Path $objDir | Out-Null
    $objects = @()
    foreach ($f in $Files) {
        $obj = Join-Path $objDir (([IO.Path]::GetFileNameWithoutExtension($f)) + ".o")
        & $Clang @Target -Os -fPIC @Flags -c (Join-Path $Dir $f) -o $obj
        if ($LASTEXITCODE -ne 0) { throw "$Name failed to compile $f" }
        $objects += $obj
    }
    if (Test-Path $Output) { Remove-Item $Output }
    & $Ar rcs $Output @objects
    if ($LASTEXITCODE -ne 0) { throw "$Name archive failed" }
}

# --- libudev-zero: SDL's hidraw backend and device discovery need libudev; there is no udev daemon on
# Android, and libudev-zero answers from sysfs instead. SDL finds its symbols with dlsym, so the daemon
# links --export-dynamic.
$udev = $Deps["libudev-zero"].Path
# Windows PowerShell drops bare inner quotes when calling a native program, so the define escapes them.
Build-Static "libudev" $udev @("udev.c", "udev_list.c", "udev_device.c", "udev_monitor.c", "udev_enumerate.c") `
    @("-std=c99", "-D_XOPEN_SOURCE=700", '-DUSB_IDS_PATH=\"/nonexistent\"') (Join-Path $Lib "libudev.a")
Copy-Item (Join-Path $udev "udev.h") (Join-Path $Include "libudev.h") -Force

# --- libusb: Xbox pads over USB are not HID; SDL drives them through libusb.
$usb = $Deps["libusb"].Path
Build-Static "libusb" $usb @("libusb/core.c", "libusb/descriptor.c", "libusb/hotplug.c", "libusb/io.c",
        "libusb/strerror.c", "libusb/sync.c", "libusb/os/linux_usbfs.c", "libusb/os/linux_netlink.c",
        "libusb/os/events_posix.c", "libusb/os/threads_posix.c") `
    @("-I$usb/android", "-I$usb/libusb", "-I$usb/libusb/os") (Join-Path $Lib "libusb-1.0.a")
$UsbInclude = Join-Path $Out "usbinclude/libusb-1.0"
New-Item -ItemType Directory -Force -Path $UsbInclude | Out-Null
Copy-Item (Join-Path $usb "libusb/libusb.h") $UsbInclude -Force

# --- SDL: only the joystick, gamepad and haptic subsystems the daemon uses.
$env:SDL_NDK_TOOLCHAIN = $Toolchain
$env:SDL_DEPS_INCLUDE = $Include
$sdlBuild = Join-Path $Out "sdl-build"
if (Test-Path $sdlBuild) { Remove-Item -Recurse -Force $sdlBuild }
$toForward = { param($p) $p -replace '\\', '/' }
& $CMake -S $Deps["sdl"].Path -B $sdlBuild -G Ninja `
    "-DCMAKE_MAKE_PROGRAM=$(& $toForward $Ninja)" `
    "-DCMAKE_TOOLCHAIN_FILE=$(& $toForward (Join-Path $DepsDir 'linux-ndk.cmake'))" `
    -DCMAKE_BUILD_TYPE=MinSizeRel -DSDL_SHARED=OFF -DSDL_STATIC=ON -DSDL_TESTS=OFF -DSDL_TEST_LIBRARY=OFF `
    -DSDL_EXAMPLES=OFF -DSDL_VIDEO=OFF -DSDL_AUDIO=OFF -DSDL_RENDER=OFF -DSDL_CAMERA=OFF -DSDL_GPU=OFF `
    -DSDL_DIALOG=OFF -DSDL_POWER=OFF -DSDL_TRAY=OFF -DSDL_UNIX_CONSOLE_BUILD=ON -DSDL_DBUS=OFF -DSDL_IBUS=OFF `
    -DSDL_LIBUDEV=ON -DSDL_HIDAPI=ON -DSDL_HIDAPI_LIBUSB=ON -DSDL_HIDAPI_LIBUSB_SHARED=OFF `
    "-DLibUSB_LIBRARY=$(& $toForward (Join-Path $Lib 'libusb-1.0.a'))" `
    "-DLibUSB_INCLUDE_PATH=$(& $toForward $UsbInclude)" `
    -DSDL_JOYSTICK=ON -DSDL_HAPTIC=ON -DSDL_SENSOR=ON
if ($LASTEXITCODE -ne 0) { throw "SDL configure failed" }
& $CMake --build $sdlBuild
if ($LASTEXITCODE -ne 0) { throw "SDL build failed" }

$config = Get-Content (Join-Path $sdlBuild "include-config-minsizerel/build_config/SDL_build_config.h") -Raw
foreach ($need in @("#define HAVE_LIBUSB 1", "#define SDL_JOYSTICK_HIDAPI 1", "#define HAVE_LIBUDEV_H 1")) {
    if (-not $config.Contains($need)) { throw "SDL was configured without '$need'" }
}
Copy-Item (Join-Path $sdlBuild "libSDL3.a") $Lib -Force
Copy-Item (Join-Path $Deps["sdl"].Path "include/SDL3") $Include -Recurse -Force
Copy-Item (Join-Path $sdlBuild "include-revision/SDL3/*") (Join-Path $Include "SDL3") -Force -ErrorAction SilentlyContinue

Set-Content -Path $Stamp -Value $InputHash -Encoding ascii
Write-Host "SDL deps built in $Out"
