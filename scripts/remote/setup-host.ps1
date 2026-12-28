# Runs on the server with admin rights (over SSH, from install-app.ps1). Sets
# up what the per-user app can't do itself:
#   - "IRIS Engine (boot)": starts the engine when Windows boots, before
#     anyone logs in, so agents and routines keep working after a restart.
#     It runs as the user without storing a password (S4U); the desktop app
#     picks up this engine when the user logs in.
#   - "IRIS Helper": the elevated helper (iris-helper.ps1) the engine starts
#     for app updates, uninstalls and Windows Update installs.
param([Parameter(Mandatory)] [string] $InstallDir, [Parameter(Mandatory)] [string] $HelperSource)

$ErrorActionPreference = 'Stop'
$user = [Security.Principal.WindowsIdentity]::GetCurrent().Name

# The helper's folder: admins write the script and the results, the user may only drop requests.
$helperDir = 'C:\ProgramData\IRIS\helper'
$queue = Join-Path $helperDir 'queue'
$results = Join-Path $helperDir 'results'
New-Item -ItemType Directory -Force $queue, $results | Out-Null
Copy-Item $HelperSource (Join-Path $helperDir 'iris-helper.ps1') -Force
icacls $helperDir /inheritance:r /grant:r 'Administrators:(OI)(CI)F' 'SYSTEM:(OI)(CI)F' "${user}:(OI)(CI)RX" | Out-Null
icacls $queue /grant:r "${user}:(OI)(CI)M" | Out-Null

# The key the engine signs its requests with. The helper's copy is for admins
# only; the engine's is with its other secrets, which agents can't read without
# the user's OK. Without it, anything running as the user could queue a request.
$dataDir = Join-Path $env:LOCALAPPDATA 'dev.iris.desktop'
$jobKey = Join-Path $helperDir 'job.key'
if (-not (Test-Path $jobKey) -or (Get-Item $jobKey).Length -lt 32) {
    New-Item -ItemType File -Force $jobKey | Out-Null
    icacls $jobKey /inheritance:r /grant:r 'Administrators:F' 'SYSTEM:F' | Out-Null
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes); $rng.Dispose()
    [IO.File]::WriteAllBytes($jobKey, $bytes)
}
New-Item -ItemType Directory -Force (Join-Path $dataDir 'secrets') | Out-Null
Copy-Item $jobKey (Join-Path $dataDir 'secrets\helper.key') -Force

$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew

# Elevated helper, started on demand by the engine (schtasks /run).
# (The user's own environment variables can make .NET load a DLL; the helper starts without them.)
$sys = [Environment]::GetFolderPath('System')
$clear = ('COR_ENABLE_PROFILING', 'COR_PROFILER', 'COR_PROFILER_PATH', 'COR_PROFILER_PATH_32', 'COR_PROFILER_PATH_64' | ForEach-Object { "set `"$_=`"" }) -join '&'
$helperAction = New-ScheduledTaskAction -Execute "$sys\cmd.exe" `
    -Argument "/d /s /c `"$clear&`"$sys\WindowsPowerShell\v1.0\powershell.exe`" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$helperDir\iris-helper.ps1`"`""
$helperPrincipal = New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Highest
Register-ScheduledTask -TaskName 'IRIS Helper' -Action $helperAction -Principal $helperPrincipal -Settings $settings -Force | Out-Null
# Let the (non-elevated) user start it: read + execute on the task.
$svc = New-Object -ComObject 'Schedule.Service'; $svc.Connect()
$task = $svc.GetFolder('\').GetTask('IRIS Helper')
$sid = (New-Object Security.Principal.NTAccount($user)).Translate([Security.Principal.SecurityIdentifier]).Value
$sddl = $task.GetSecurityDescriptor(4) + "(A;;GRGX;;;$sid)"
$task.SetSecurityDescriptor($sddl, 0)

# The engine at boot, logging next to the app's own engine log.
$engine = Join-Path $InstallDir 'iris-engine.exe'
$bootAction = New-ScheduledTaskAction -Execute 'cmd.exe' `
    -Argument "/c `"`"$engine`" >> `"$dataDir\logs\engine-boot.log`" 2>&1`"" -WorkingDirectory $InstallDir
$bootTrigger = New-ScheduledTaskTrigger -AtStartup
$bootPrincipal = New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Limited
$bootSettings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 5 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName 'IRIS Engine (boot)' -Action $bootAction -Trigger $bootTrigger `
    -Principal $bootPrincipal -Settings $bootSettings -Force | Out-Null

'host tasks ready'
