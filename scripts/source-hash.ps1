# Dot-source this for Get-SourceHash: one SHA-256 over a set of files, by content and path.
#
# Not by date: git does not keep them, so after a checkout or a branch switch dates say nothing about
# what was built from what. Line endings are left out, because git rewrites those too.
function Get-SourceHash([string]$Root, [string[]]$Paths) {
    $base = (Resolve-Path $Root).Path.TrimEnd('\', '/').Length + 1
    $byName = New-Object 'System.Collections.Generic.SortedDictionary[string,string]' ([StringComparer]::Ordinal)
    foreach ($path in $Paths) {
        $full = (Resolve-Path $path).Path
        $byName[$full.Substring($base).Replace('\', '/')] = $full
    }
    $latin1 = [Text.Encoding]::GetEncoding(28591) # one character per byte, whatever the file holds
    $all = New-Object Text.StringBuilder
    foreach ($entry in $byName.GetEnumerator()) {
        $text = $latin1.GetString([IO.File]::ReadAllBytes($entry.Value)).Replace("`r`n", "`n")
        [void]$all.Append($entry.Key).Append("`n").Append($text.Length).Append("`n").Append($text)
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $sum = $sha.ComputeHash($latin1.GetBytes($all.ToString())) } finally { $sha.Dispose() }
    return ([BitConverter]::ToString($sum) -replace '-', '').ToLower()
}

# Everything the daemon binary is made from: our C, and the pinned versions and patches of the SDL
# layer linked into it.
function Get-InputMirrorSourceHash([string]$Root) {
    $files = @(Get-ChildItem -Path (Join-Path $Root "android/app/src/main/native") -Include *.c, *.h -Recurse) +
        @(Get-ChildItem -Path (Join-Path $Root "third-party/sdl") -Recurse -File |
            Where-Object { $_.FullName -notmatch '[\\/]licenses[\\/]' })
    return Get-SourceHash $Root ($files | ForEach-Object { $_.FullName })
}
