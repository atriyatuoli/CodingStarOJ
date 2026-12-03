[CmdletBinding()]
param(
    [ValidateSet('serve', 'build', 'start', 'stop', 'status', 'diagnose', 'logs', 'restart', 'sync-knowledge', 'search-knowledge', 'knowledge-manifest', 'knowledge-sync-status', 'unlock-knowledge-sync', 'quota-list', 'quota-init', 'quota-release')]
    [string]$Action = 'serve',
    [string]$Query = '',
    [string]$Permit = '',
    [switch]$ConfirmProviderIdle,
    [switch]$ConfirmProviderFinished,
    [switch]$ConfirmKnowledgeSync,
    [switch]$ConfirmSyncStopped,
    [string]$SyncLockToken = '',
    [string]$EnvFile = '',
    [ValidateRange(1, 180)][int]$WaitSeconds = 60
)

$ErrorActionPreference = 'Stop'
if (-not $EnvFile) { $EnvFile = Join-Path $PSScriptRoot '.env' }
[Console]::OutputEncoding = New-Object Text.UTF8Encoding($false)
. (Join-Path $PSScriptRoot '..\back-end\CodingStarOJ\scripts\runtime-process.ps1')
$python = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
if ($Action -eq 'build') {
    if (-not (Test-Path -LiteralPath $python)) {
        & python -m venv (Join-Path $PSScriptRoot '.venv')
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    & $python -m pip install --require-hashes -r (Join-Path $PSScriptRoot 'requirements.lock')
    exit $LASTEXITCODE
}
$envPath = $EnvFile
if (-not (Test-Path -LiteralPath $envPath) -and $Action -notin @('status', 'diagnose', 'stop', 'logs')) {
    throw "Missing $envPath. Copy .env.example to .env and fill in local values."
}

Import-CodingStarEnvironment $envPath
if (-not $env:AGENT_PORT) { $env:AGENT_PORT = '8001' }

$port = 0
if (-not [int]::TryParse($env:AGENT_PORT, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
    throw 'AGENT_PORT must be between 1 and 65535'
}
$runtimeDirectory = Join-Path $PSScriptRoot ".runtime\agent-$port"
$statePath = Join-Path $runtimeDirectory 'process.json'

function Get-ManagedAgent {
    return Get-CodingStarManagedProcess $statePath '-m codingstar_agent'
}

function Get-AgentStatus {
    $managed = Get-ManagedAgent
    $listeners = @(Get-CodingStarListeners $port)
    $state = if ($managed) { 'RUNNING' } elseif ($listeners.Count) { 'UNMANAGED' } else { 'STOPPED' }
    $result = [ordered]@{ service = 'oj-agent'; process = $state; pid = $null; port = $port; listenerOwned = $false; readiness = 'UNKNOWN'; registration = 'UNKNOWN'; logs = $runtimeDirectory }
    if ($managed) {
        $result.pid = $managed.State.pid
        $result.listenerOwned = $listeners -contains $managed.State.pid
        if ($result.listenerOwned) {
            try {
                $snapshot = Invoke-CodingStarHttp $port '/v1/runtime' $env:AGENT_API_TOKEN -TokenHeader 'X-Agent-Token'
                if ($snapshot.Status -eq 200 -and $snapshot.Data.pid -eq $managed.State.pid -and
                        (-not $managed.State.instance -or $snapshot.Data.instance -eq $managed.State.instance)) {
                    $result.readiness = if ($snapshot.Data.ready) { 'UP' } else { 'DOWN' }
                    $result.registration = $snapshot.Data.registration
                    $result.runtime = $snapshot.Data
                }
            } catch { $result.readiness = 'UNAVAILABLE' }
        }
    }
    return $result
}

if ($Action -in @('status', 'diagnose')) {
    $status = Get-AgentStatus
    $status | ConvertTo-Json -Depth 10
    if ($Action -eq 'diagnose' -and ($status.readiness -ne 'UP' -or $status.registration -notin @('DISABLED', 'ACKNOWLEDGED'))) { exit 1 }
    exit 0
}
if ($Action -eq 'logs') {
    foreach ($file in Get-ChildItem -LiteralPath $runtimeDirectory -Filter '*.log' -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime) {
        if ($Query) { Get-Content -LiteralPath $file.FullName -Tail 500 -Encoding UTF8 | Select-String -SimpleMatch $Query | ForEach-Object { $_.Line } }
        else { Get-Content -LiteralPath $file.FullName -Tail 80 -Encoding UTF8 }
    }
    exit 0
}
if ($Action -in @('stop', 'restart')) {
    $managed = Get-ManagedAgent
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
    } elseif (@(Get-CodingStarListeners $port).Count) { throw 'Unmanaged listener; refusing to stop it' }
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
        $state = @{ pid = $process.Id; startedAt = $process.StartTime.ToUniversalTime().ToString('o'); port = $port; stopFile = $env:AGENT_STOP_FILE }
        Write-CodingStarState $statePath $state
        $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
        do {
            if ($process.HasExited) { throw 'Agent exited during startup; inspect private runtime logs' }
            # Windows venv python.exe can be a redirector. Adopt only its direct
            # child with the expected command and the listener owned by that child.
            $listeners = @(Get-CodingStarListeners $port)
            if ($listeners.Count -eq 1 -and $listeners[0] -ne $state.pid) {
                $child = Get-CimInstance Win32_Process -Filter "ProcessId=$($listeners[0])"
                if ($child.ParentProcessId -eq $process.Id -and $child.CommandLine -match '(?:^|\s)-m\s+codingstar_agent(?:\s|$)') {
                    $actual = Get-Process -Id $child.ProcessId
                    $state.pid = $actual.Id
                    $state.startedAt = $actual.StartTime.ToUniversalTime().ToString('o')
                    Write-CodingStarState $statePath $state
                }
            }
            $status = Get-AgentStatus
            if ($status.readiness -eq 'UP') {
                $state.instance = $status.runtime.instance
                Write-CodingStarState $statePath $state
                $status | ConvertTo-Json -Depth 10
                exit 0
            }
            Start-Sleep -Milliseconds 250
        } while ([DateTime]::UtcNow -lt $deadline)
        throw 'Agent startup deadline exceeded; PID retained for diagnosis'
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
