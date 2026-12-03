[CmdletBinding()]
param(
    [ValidateSet('serve', 'build', 'start', 'stop', 'status', 'diagnose', 'restart', 'logs')][string]$Action = 'serve',
    [ValidateRange(1, 65535)][int]$Port = 5173,
    [string]$EnvFile = '',
    [string]$RuntimeDirectory = '',
    [ValidateRange(1, 180)][int]$WaitSeconds = 30
)
$ErrorActionPreference = 'Stop'
if (-not $EnvFile) { $EnvFile = Join-Path $PSScriptRoot '.env' }
[Console]::OutputEncoding = New-Object Text.UTF8Encoding($false)
. (Join-Path $PSScriptRoot '..\back-end\CodingStarOJ\scripts\runtime-process.ps1')
Import-CodingStarEnvironment $EnvFile
$entry = Join-Path $PSScriptRoot 'scripts\dev-server.mjs'
if (-not $RuntimeDirectory) { $RuntimeDirectory = Join-Path $PSScriptRoot ".runtime\frontend-$Port" }
$RuntimeDirectory = [IO.Path]::GetFullPath($RuntimeDirectory)
$statePath = Join-Path $RuntimeDirectory 'process.json'
function Get-FrontendStatus {
    $managed = Get-CodingStarManagedProcess $statePath $entry
    $listeners = @(Get-CodingStarListeners $Port)
    $state = if ($managed) { 'RUNNING' } elseif ($listeners.Count) { 'UNMANAGED' } else { 'STOPPED' }
    $result = [ordered]@{ service = 'frontend'; process = $state; port = $Port; pid = $null; listenerOwned = $false; readiness = 'UNKNOWN'; registration = 'NOT_APPLICABLE'; logs = $RuntimeDirectory }
    if ($managed) {
        $result.pid = $managed.State.pid
        $result.listenerOwned = $listeners -contains $managed.State.pid
        $result.instance = $managed.State.instance
        if ($result.listenerOwned) {
            try { if ((Invoke-CodingStarHttp $Port '/').Status -eq 200) { $result.readiness = 'UP' } } catch { $result.readiness = 'UNAVAILABLE' }
        }
    }
    return $result
}
if ($Action -eq 'build') {
    Push-Location $PSScriptRoot
    try { & npm.cmd run build; exit $LASTEXITCODE } finally { Pop-Location }
}
if ($Action -in @('status', 'diagnose')) {
    $status = Get-FrontendStatus
    $status | ConvertTo-Json -Depth 6
    if ($Action -eq 'diagnose' -and $status.readiness -ne 'UP') { exit 1 }
    exit 0
}
if ($Action -eq 'logs') {
    Get-ChildItem -LiteralPath $RuntimeDirectory -Filter '*.log' -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | ForEach-Object { Get-Content -LiteralPath $_.FullName -Tail 80 -Encoding UTF8 }
    exit 0
}
if ($Action -in @('stop', 'restart')) {
    $managed = Get-CodingStarManagedProcess $statePath $entry
    if ($managed) {
        $stopPath = [IO.Path]::GetFullPath($managed.State.stopFile)
        if (-not $stopPath.StartsWith($RuntimeDirectory + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid managed stop path' }
        [IO.File]::WriteAllText($stopPath, 'stop')
        if (-not $managed.Process.WaitForExit($WaitSeconds * 1000)) { throw 'Frontend shutdown deadline exceeded; inspect runtime logs' }
        Remove-Item -LiteralPath $statePath
    } elseif (@(Get-CodingStarListeners $Port).Count) { throw 'Unmanaged listener; refusing to stop it' }
    if ($Action -eq 'stop') { @{ service = 'frontend'; process = 'STOPPED'; port = $Port } | ConvertTo-Json; exit 0 }
}
if (@(Get-CodingStarListeners $Port).Count -or (Get-CodingStarManagedProcess $statePath $entry)) { throw 'Application or port is already occupied' }
$env:FRONTEND_PORT = [string]$Port
$previousStopFile = $env:CODINGSTAR_FRONTEND_STOP_FILE
if ($Action -eq 'serve') {
    Push-Location $PSScriptRoot
    try {
        $env:CODINGSTAR_FRONTEND_STOP_FILE = $null
        & node $entry
        exit $LASTEXITCODE
    } finally {
        $env:CODINGSTAR_FRONTEND_STOP_FILE = $previousStopFile
        Pop-Location
    }
}
$instance = [guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Path $RuntimeDirectory -Force | Out-Null
try {
    $env:CODINGSTAR_FRONTEND_STOP_FILE = Join-Path $RuntimeDirectory "$instance.stop"
    $process = Start-Process -FilePath (Get-Command node).Source -ArgumentList @("`"$entry`"") -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $RuntimeDirectory "$instance.log") -RedirectStandardError (Join-Path $RuntimeDirectory "$instance.err.log")
    Write-CodingStarState $statePath @{ pid = $process.Id; startedAt = $process.StartTime.ToUniversalTime().ToString('o'); instance = $instance; stopFile = $env:CODINGSTAR_FRONTEND_STOP_FILE }
    $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
    do {
        if ($process.HasExited) { throw 'Frontend exited during startup; inspect runtime logs' }
        $status = Get-FrontendStatus
        if ($status.readiness -eq 'UP') { $status | ConvertTo-Json -Depth 6; exit 0 }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Frontend startup deadline exceeded; PID retained for diagnosis'
} finally {
    $env:CODINGSTAR_FRONTEND_STOP_FILE = $previousStopFile
}
