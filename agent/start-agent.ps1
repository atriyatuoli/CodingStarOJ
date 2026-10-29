[CmdletBinding()]
param(
    [ValidateSet('serve', 'start', 'stop', 'status', 'restart', 'sync-knowledge', 'search-knowledge', 'knowledge-manifest', 'knowledge-sync-status', 'unlock-knowledge-sync', 'quota-list', 'quota-init', 'quota-release')]
    [string]$Action = 'serve',
    [string]$Query = '',
    [string]$Permit = '',
    [switch]$ConfirmProviderIdle,
    [switch]$ConfirmProviderFinished,
    [switch]$ConfirmKnowledgeSync,
    [switch]$ConfirmSyncStopped,
    [string]$SyncLockToken = '',
    [string]$EnvFile = (Join-Path $PSScriptRoot '.env')
)

$ErrorActionPreference = 'Stop'
$envPath = $EnvFile
if (-not (Test-Path -LiteralPath $envPath)) {
    throw "Missing $envPath. Copy .env.example to .env and fill in local values."
}

foreach ($line in Get-Content -LiteralPath $envPath -Encoding UTF8) {
    $trimmed = $line.Trim()
    if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith('#')) {
        continue
    }
    $parts = $trimmed -split '=', 2
    if ($parts.Count -ne 2) {
        continue
    }
    $name = $parts[0].Trim()
    $value = $parts[1].Trim()
    if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    Set-Item -Path ("Env:" + $name) -Value $value
}

$port = 0
if (-not [int]::TryParse($env:AGENT_PORT, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
    throw 'AGENT_PORT must be between 1 and 65535'
}
$runtimeDirectory = Join-Path $PSScriptRoot ".runtime\agent-$port"
$statePath = Join-Path $runtimeDirectory 'process.json'

function Get-ManagedAgent {
    if (-not (Test-Path -LiteralPath $statePath)) { return $null }
    $state = Get-Content -LiteralPath $statePath -Raw -Encoding UTF8 | ConvertFrom-Json
    $running = Get-Process -Id $state.pid -ErrorAction SilentlyContinue
    if ($null -eq $running -or $running.StartTime.ToUniversalTime().ToString('o') -ne $state.startedAt) { return $null }
    $command = (Get-CimInstance Win32_Process -Filter "ProcessId=$($state.pid)").CommandLine
    if ($command -notmatch '(?:^|\s)-m\s+codingstar_agent(?:\s|$)') {
        throw 'Recorded PID does not belong to the managed Agent; refusing to stop it.'
    }
    return @{ Process = $running; State = $state }
}

if ($Action -in @('stop', 'status', 'restart')) {
    $managed = Get-ManagedAgent
    if ($Action -eq 'status') {
        if ($null -eq $managed) { Write-Output 'Agent is stopped.'; exit 0 }
        $ready = $false
        try { $ready = (Invoke-RestMethod "http://127.0.0.1:$port/ready" -TimeoutSec 2).ready } catch { }
        Write-Output "Agent PID $($managed.State.pid), port $port, ready=$ready; logs: $runtimeDirectory"
        exit 0
    }
    if ($null -ne $managed) {
        $stopPath = [IO.Path]::GetFullPath($managed.State.stopFile)
        $expectedDirectory = [IO.Path]::GetFullPath($runtimeDirectory) + [IO.Path]::DirectorySeparatorChar
        if (-not $stopPath.StartsWith($expectedDirectory, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Recorded stop file is outside the managed runtime directory.'
        }
        [IO.File]::WriteAllText($stopPath, 'stop')
        $grace = if ($env:AGENT_SHUTDOWN_GRACE_SECONDS) { [double]$env:AGENT_SHUTDOWN_GRACE_SECONDS } else { 30 }
        $startup = if ($env:NACOS_STARTUP_TIMEOUT_SECONDS) { [double]$env:NACOS_STARTUP_TIMEOUT_SECONDS } else { 20 }
        if (-not $managed.Process.WaitForExit([int](($grace + $startup + 12) * 1000))) {
            throw "Agent did not stop within its deadline; inspect $runtimeDirectory."
        }
        Remove-Item -LiteralPath $statePath
    }
    if ($Action -eq 'stop') { Write-Output 'Agent stopped.'; exit 0 }
    $Action = 'start'
}

$required = if ($Action -like 'quota-*') { @('LLM_QUOTA_REDIS_URL') } elseif ($Action -in @('serve', 'start')) { @('AGENT_API_TOKEN', 'LLM_BASE_URL', 'LLM_API_KEY', 'LLM_MODEL') } else { @('MILVUS_URI', 'MILVUS_TOKEN') }
foreach ($name in $required) {
    $value = [Environment]::GetEnvironmentVariable($name, 'Process')
    if ([string]::IsNullOrWhiteSpace($value) -or $value -like 'replace-with-*') {
        throw "$name is missing or still uses a placeholder in .env"
    }
}

$existingListeners = if ($Action -in @('serve', 'start')) { @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) } else { @() }
if ($existingListeners.Count -gt 0) {
    $owners = ($existingListeners | Select-Object -ExpandProperty OwningProcess -Unique) -join ', '
    throw "Agent port $port is already in use (PID $owners). Stop the existing CodingStarOJ Agent before starting another instance."
}

$python = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $python)) {
    throw 'Missing Agent virtual environment. Run python -m venv .venv, then .\.venv\Scripts\python.exe -m pip install --require-hashes -r requirements.lock from agent/.'
}
$env:PYTHONIOENCODING = 'utf-8'
if ($Action -eq 'start') {
    if ($null -ne (Get-ManagedAgent)) { throw 'The managed Agent is already running.' }
    New-Item -Path $runtimeDirectory -ItemType Directory -Force | Out-Null
    $instance = [guid]::NewGuid().ToString('N')
    $previousStopFile = $env:AGENT_STOP_FILE
    try {
        $env:AGENT_STOP_FILE = Join-Path $runtimeDirectory "$instance.stop"
        $process = Start-Process -FilePath $python -ArgumentList @('-m', 'codingstar_agent') -WorkingDirectory $PSScriptRoot `
            -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtimeDirectory "$instance.log") `
            -RedirectStandardError (Join-Path $runtimeDirectory "$instance.err.log")
        @{ pid = $process.Id; startedAt = $process.StartTime.ToUniversalTime().ToString('o'); port = $port; stopFile = $env:AGENT_STOP_FILE } |
            ConvertTo-Json | Set-Content -LiteralPath $statePath -Encoding UTF8
        Write-Output "Agent starting: PID $($process.Id), port $port; logs: $runtimeDirectory. Use -Action status to check readiness."
    } finally {
        $env:AGENT_STOP_FILE = $previousStopFile
    }
    exit 0
}
Push-Location $PSScriptRoot
try {
    switch ($Action) {
        'quota-list' { & $python -m codingstar_agent.quota list }
        'quota-init' {
            if (-not $ConfirmProviderIdle) { throw 'quota-init requires -ConfirmProviderIdle after verifying no in-flight provider calls.' }
            & $python -m codingstar_agent.quota init --confirm-provider-idle
        }
        'quota-release' {
            if (-not $Permit -or -not $ConfirmProviderFinished) { throw 'quota-release requires -Permit and -ConfirmProviderFinished.' }
            & $python -m codingstar_agent.quota release --permit $Permit --confirm-provider-finished
        }
        'sync-knowledge' {
            if (-not $ConfirmKnowledgeSync) { throw 'sync-knowledge requires -ConfirmKnowledgeSync after reviewing knowledge-manifest.' }
            & $python -m codingstar_agent.knowledge sync --confirm-sync
        }
        'knowledge-manifest' { & $python -m codingstar_agent.knowledge manifest }
        'knowledge-sync-status' { & $python -m codingstar_agent.knowledge sync-status }
        'unlock-knowledge-sync' {
            if (-not $SyncLockToken -or -not $ConfirmSyncStopped) { throw 'unlock-knowledge-sync requires -SyncLockToken and -ConfirmSyncStopped after reconciling all Milvus operations.' }
            & $python -m codingstar_agent.knowledge unlock-sync --lock-token $SyncLockToken --confirm-sync-stopped
        }
        'search-knowledge' { & $python -m codingstar_agent.knowledge search $Query }
        default {
            Write-Host "Starting CodingStarOJ Agent on http://$($env:AGENT_HOST):$($env:AGENT_PORT)"
            & $python -m codingstar_agent
        }
    }
    $runExitCode = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $runExitCode
