# I.R.I.S. helper: runs elevated (the "IRIS Helper" scheduled task) so the
# engine, which never has admin rights, can update and remove software and
# install Windows updates. It only does the named actions below.
#
# The engine drops signed requests into the queue folder. The queue is writable
# by the user's own programs, so nothing in it is trusted: a request counts only
# if it is signed with the key setup-host.ps1 gave the engine, is recent, and
# hasn't been done before. Results go to a folder only admins can write, so a
# planted link in the queue can't make this script write somewhere else.
# Script, key and results live in C:\ProgramData\IRIS\helper.
param([string] $Root = 'C:\ProgramData\IRIS\helper', [switch] $CheckOnly)

# Windows' own modules and programs only: the user's module and PATH folders
# are writable without admin rights.
$sys = [Environment]::GetFolderPath('System')
$env:PSModulePath = "$sys\WindowsPowerShell\v1.0\Modules"
$env:Path = "$sys;$([Environment]::GetFolderPath('Windows'));$sys\Wbem;$sys\WindowsPowerShell\v1.0"

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$queue = Join-Path $Root 'queue'
$results = Join-Path $Root 'results'
$keyFile = Join-Path $Root 'job.key'
$maxAge = 2 * 60 * 60 * 1000      # ms; a request may wait for a long update before it
$maxSize = 64KB

# Package ids look like "Microsoft.Edge" or "7zip.7zip"; nothing else gets through.
function Test-Id([string] $id) { return $id -match '^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}\z' }

$wingetArgs = @('--silent', '--accept-package-agreements', '--accept-source-agreements', '--disable-interactivity')

# winget from its install folder, which only Windows can write. The "winget" on
# the PATH is a link in the user's own profile.
function Get-Winget {
    $base = Join-Path ([Environment]::GetFolderPath('ProgramFiles')) 'WindowsApps\Microsoft.DesktopAppInstaller_'
    $pkg = Get-AppxPackage -Name Microsoft.DesktopAppInstaller | Sort-Object { [version]$_.Version } -Descending | Select-Object -First 1
    if ($pkg) {
        $exe = Join-Path $pkg.InstallLocation 'winget.exe'
        if ($exe.StartsWith($base, [StringComparison]::OrdinalIgnoreCase) -and $exe -notmatch '\.\.' -and (Test-Path -LiteralPath $exe)) { return $exe }
    }
    throw 'winget (App Installer) was not found in its Windows folder'
}

function Invoke-Action($req) {
    switch ($req.action) {
        'update_apps' {
            $winget = Get-Winget
            if ($req.all) {
                & $winget upgrade --all --include-unknown @wingetArgs 2>&1 | Out-String
            } else {
                foreach ($id in @($req.ids)) {
                    if (-not (Test-Id $id)) { "skipped invalid id: $id"; continue }
                    "== $id"
                    & $winget upgrade --id $id --exact @wingetArgs 2>&1 | Out-String
                }
            }
        }
        'uninstall_app' {
            if (-not (Test-Id $req.id)) { return "invalid id: $($req.id)" }
            $winget = Get-Winget
            & $winget uninstall --id $req.id --exact --silent --accept-source-agreements --disable-interactivity 2>&1 | Out-String
        }
        'install_app' {
            if (-not (Test-Id $req.id)) { return "invalid id: $($req.id)" }
            $winget = Get-Winget
            & $winget install --id $req.id --exact @wingetArgs 2>&1 | Out-String
        }
        'windows_updates_install' {
            $session = New-Object -ComObject Microsoft.Update.Session
            $found = $session.CreateUpdateSearcher().Search("IsInstalled=0 and IsHidden=0 and Type='Software'")
            $updates = New-Object -ComObject Microsoft.Update.UpdateColl
            foreach ($u in $found.Updates) {
                if (-not $u.EulaAccepted) { $u.AcceptEula() }
                [void]$updates.Add($u)
            }
            if ($updates.Count -eq 0) { return 'No Windows updates to install.' }
            $titles = ($found.Updates | ForEach-Object { "- $($_.Title)" }) -join "`n"
            $downloader = $session.CreateUpdateDownloader(); $downloader.Updates = $updates; [void]$downloader.Download()
            $installer = $session.CreateUpdateInstaller(); $installer.Updates = $updates
            $result = $installer.Install()
            "Installed $($updates.Count) update(s), result code $($result.ResultCode) (2 = succeeded). Restart needed: $($result.RebootRequired)`n$titles"
        }
        default { "unknown action: $($req.action)" }
    }
}

# The signed request in this file, or an error. The signature covers the id, the
# time and the exact text of the job.
function Read-Request([IO.FileInfo] $file, [string] $id, [byte[]] $key) {
    if ($file.Length -gt $maxSize) { throw 'the request is too big' }
    $envelope = [IO.File]::ReadAllText($file.FullName) | ConvertFrom-Json
    $sig = [string]$envelope.sig
    if ($sig -notmatch '^[0-9a-f]{64}\z') { throw 'the request is not signed' }
    $hmac = New-Object Security.Cryptography.HMACSHA256 (, $key)
    $text = "$id`n$([long]$envelope.at)`n$([string]$envelope.job)"
    $want = -join ($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($text)) | ForEach-Object { $_.ToString('x2') })
    $diff = 0
    for ($i = 0; $i -lt 64; $i++) { $diff = $diff -bor ([int]$want[$i] -bxor [int]$sig[$i]) }
    if ($diff -ne 0) { throw 'the signature is wrong' }
    $age = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - [long]$envelope.at
    if ($age -gt $maxAge -or $age -lt -60000) { throw 'the request is too old' }
    return ([string]$envelope.job | ConvertFrom-Json)
}

$key = [byte[]]@()
if (Test-Path -LiteralPath $keyFile) { $key = [IO.File]::ReadAllBytes($keyFile) }

# Old results: kept a day, which is longer than a request stays valid.
Get-ChildItem -LiteralPath $results -Filter '*.res.json' -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTimeUtc -lt [DateTime]::UtcNow.AddDays(-1) } | Remove-Item -Force

# Look again after each round: a request that arrives while a long update runs
# doesn't start a second helper.
$seen = @{}
do {
    $worked = $false
    foreach ($file in @(Get-ChildItem -LiteralPath $queue -Filter '*.req.json' -File -ErrorAction SilentlyContinue)) {
        if ($seen[$file.Name]) { continue }
        $seen[$file.Name] = $true
        $worked = $true
        $id = $file.Name -replace '\.req\.json$', ''
        if ($id -match '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\z') {
            $resPath = Join-Path $results "$id.res.json"
            if (-not (Test-Path -LiteralPath $resPath)) {
                try {
                    if ($key.Length -lt 32) { throw 'the helper has no key; run setup-host.ps1 again' }
                    $req = Read-Request $file $id $key
                    # Written first, so the same request can't be done twice.
                    '{"pending":true}' | Set-Content -LiteralPath $resPath -Encoding UTF8
                    $output = if ($CheckOnly) { "accepted: $($req.action)" } else { (Invoke-Action $req) -join "`n" }
                    @{ ok = $true; output = $output } | ConvertTo-Json -Compress | Set-Content -LiteralPath $resPath -Encoding UTF8
                } catch {
                    @{ ok = $false; output = "$_" } | ConvertTo-Json -Compress | Set-Content -LiteralPath $resPath -Encoding UTF8
                }
            }
        }
        Remove-Item -LiteralPath $file.FullName -Force -ErrorAction SilentlyContinue
    }
} while ($worked)
