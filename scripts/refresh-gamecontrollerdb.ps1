# Refresh the bundled SDL_GameControllerDB, keeping only platform:Linux entries.
# The daemon reads the pad's Linux event stream, and the app resolves database indices with SDL's
# Linux walk; entries for other platforms number their controls differently and must not ship.
$ErrorActionPreference = 'Stop'
$source = 'https://raw.githubusercontent.com/mdqinc/SDL_GameControllerDB/master/gamecontrollerdb.txt'
$target = Join-Path $PSScriptRoot '..\android\data\src\main\assets\gamecontrollerdb.txt'
$lines = (Invoke-WebRequest -UseBasicParsing $source).Content -split "`n"
$kept = $lines | Where-Object { $_ -match '^#' -or $_ -match 'platform:Linux' }
Set-Content -Path $target -Value $kept -Encoding utf8NoBOM
Write-Host "Kept $(@($kept | Where-Object { $_ -notmatch '^#' }).Count) Linux entries"
