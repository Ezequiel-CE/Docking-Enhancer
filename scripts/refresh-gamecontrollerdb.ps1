# Refresh the bundled SDL_GameControllerDB, keeping only platform:Linux entries.
# The daemon reads the pad's Linux event stream, and the app resolves database indices with SDL's
# Linux walk; entries for other platforms number their controls differently and must not ship.
$ErrorActionPreference = 'Stop'
$source = 'https://raw.githubusercontent.com/mdqinc/SDL_GameControllerDB/master/gamecontrollerdb.txt'
$target = Join-Path $PSScriptRoot '..\android\data\src\main\assets\gamecontrollerdb.txt'
$lines = (Invoke-WebRequest -UseBasicParsing $source).Content -split "`n"
$kept = $lines | Where-Object { $_ -match '^#' -or $_ -match 'platform:Linux' }
# Written through .NET: Windows PowerShell's own "utf8" adds a BOM, which would spoil the first line.
[IO.File]::WriteAllLines([IO.Path]::GetFullPath($target), [string[]]$kept, (New-Object Text.UTF8Encoding($false)))
Write-Host "Kept $(@($kept | Where-Object { $_ -notmatch '^#' }).Count) Linux entries"
