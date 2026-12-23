# Build the Pico 2 W test pad: tools/pico-pad -> pico-pad.uf2.
#
# Versions, URLs and SHA-256 sums live in tools/pico-pad/VERSIONS. Everything is kept out of the repo,
# under %USERPROFILE%\.docking-enhancer: pico-cache (archives), pico-tools (unpacked), pico-build
# (output). OneDrive syncs the repo, and the toolchain alone is over 1 GB unpacked. Not under
# %LOCALAPPDATA%: inside a packaged app Windows redirects that to a path so long that gcc cannot open
# its own headers.
#
# The network comes from pico-wifi.txt in that folder, two lines: red=<name> and clave=<password>.
# The password ends up inside the .uf2, so neither file belongs in the repo.
param([string]$WifiFile = (Join-Path $env:USERPROFILE ".docking-enhancer/pico-wifi.txt"))

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$Source = Join-Path (Resolve-Path (Join-Path $PSScriptRoot "..")) "tools/pico-pad"
$Base = Join-Path $env:USERPROFILE ".docking-enhancer"
$Cache = Join-Path $Base "pico-cache"
$Tools = Join-Path $Base "pico-tools"
$Build = Join-Path $Base "pico-build"

$Wifi = @{}
if (Test-Path $WifiFile) {
    foreach ($line in Get-Content $WifiFile -Encoding UTF8) {
        if ($line -match '^\s*(red|clave)\s*=(.*)$') { $Wifi[$Matches[1].ToLower()] = $Matches[2].Trim() }
    }
}
if (-not $Wifi["red"]) { throw "Write the WiFi network in $WifiFile, as red=<name> and clave=<password>" }

$CMakeDir = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\cmake" -Directory -ErrorAction SilentlyContinue |
    Sort-Object { try { [version]$_.Name } catch { [version]"0.0" } } -Descending | Select-Object -First 1
if ($null -eq $CMakeDir) {
    throw "No CMake found under $env:LOCALAPPDATA\Android\Sdk\cmake (install it from the SDK Manager)"
}
$CMake = Join-Path $CMakeDir.FullName "bin/cmake.exe"
$Ninja = Join-Path $CMakeDir.FullName "bin/ninja.exe"

New-Item -ItemType Directory -Force -Path $Cache, $Tools | Out-Null
$Paths = @{}
foreach ($line in Get-Content (Join-Path $Source "VERSIONS")) {
    if ($line -match '^\s*(#|$)') { continue }
    $name, $url, $sha, $dir = $line -split "`t"
    $archive = Join-Path $Cache ([IO.Path]::GetFileName($url))
    if (-not (Test-Path $archive)) {
        Write-Host "Downloading $url"
        Invoke-WebRequest -Uri $url -OutFile "$archive.part" -UseBasicParsing
        Move-Item "$archive.part" $archive
    }
    $actual = (Get-FileHash -Algorithm SHA256 -Path $archive).Hash.ToLower()
    if ($actual -ne $sha) {
        throw "$name archive hash mismatch: expected $sha, got $actual. If VERSIONS is right, delete $archive"
    }
    # Named after the hash, so an update never builds with what an older archive left behind.
    $dest = Join-Path $Tools "$name-$($sha.Substring(0, 12))"
    if (-not (Test-Path "$dest.ok")) {
        if (Test-Path $dest) { Remove-Item -Recurse -Force $dest }
        New-Item -ItemType Directory -Path $dest | Out-Null
        # By path: with Git Bash first in PATH, tar.exe is one that reads "C:" as a remote host.
        & "$env:SystemRoot\System32\tar.exe" -xf $archive -C $dest
        if ($LASTEXITCODE -ne 0) { throw "Could not extract $archive" }
        New-Item -ItemType File -Path "$dest.ok" | Out-Null
    }
    $Paths[$name] = Join-Path $dest $dir
}

$Gcc = Get-ChildItem $Paths["toolchain"] -Recurse -Filter "arm-none-eabi-gcc.exe" | Select-Object -First 1
if ($null -eq $Gcc) { throw "No arm-none-eabi-gcc.exe in the toolchain archive" }

$toForward = { param($p) $p -replace '\\', '/' }
$env:PICO_SDK_PATH = & $toForward $Paths["pico-sdk"]
if (Test-Path $Build) { Remove-Item -Recurse -Force $Build }
# As bytes, so no character of a name or password needs escaping in C.
$toBytes = { param($text) (@([Text.Encoding]::UTF8.GetBytes([string]$text)) + 0) -join "," }
$Generated = Join-Path $Build "wifi"
New-Item -ItemType Directory -Force -Path $Generated | Out-Null
Set-Content -Path (Join-Path $Generated "wifi_config.h") -Encoding ascii -Value @(
    "static const char wifi_ssid[] = {$(& $toBytes $Wifi['red'])};"
    "static const char wifi_password[] = {$(& $toBytes $Wifi['clave'])};")
& $CMake -S $Source -B $Build -G Ninja -DCMAKE_BUILD_TYPE=Release `
    "-DCMAKE_MAKE_PROGRAM=$(& $toForward $Ninja)" `
    "-DPICO_TOOLCHAIN_PATH=$(& $toForward $Gcc.DirectoryName)" `
    "-DPICO_TINYUSB_PATH=$(& $toForward $Paths['tinyusb'])" `
    "-DPICO_CYW43_DRIVER_PATH=$(& $toForward $Paths['cyw43-driver'])" `
    "-DPICO_LWIP_PATH=$(& $toForward $Paths['lwip'])" `
    "-DPICO_BTSTACK_PATH=$(& $toForward $Paths['btstack'])" `
    "-DWIFI_CONFIG_DIR=$(& $toForward $Generated)" `
    "-Dpioasm_DIR=$(& $toForward $Paths['pioasm'])" `
    "-Dpicotool_DIR=$(& $toForward $Paths['picotool'])"
if ($LASTEXITCODE -ne 0) { throw "Configure failed" }
& $CMake --build $Build
if ($LASTEXITCODE -ne 0) { throw "Build failed" }

$Uf2 = Join-Path $Build "pico-pad.uf2"
& (Join-Path $Paths["picotool"] "picotool.exe") info -a $Uf2
if ($LASTEXITCODE -ne 0) { throw "picotool cannot read $Uf2" }
Write-Host "Built $Uf2"
