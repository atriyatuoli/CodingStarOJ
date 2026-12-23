[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('user-service', 'submission-service', 'problem-service', 'contest-service', 'coach-service', 'assignment-service', 'judge-service', 'gateway')]
    [string]$Service,
    [ValidateSet('serve', 'build', 'start', 'stop', 'status', 'diagnose', 'restart', 'logs', 'trace')]
    [string]$Action = 'serve',
    [string]$EnvFile = '',
    [string]$JarPath = '',
    [ValidateRange(0, 65535)][int]$Port = 0,
    [string]$RuntimeDirectory = '',
    [string]$Task = '',
    [ValidateRange(1, 180)][int]$WaitSeconds = 90
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object Text.UTF8Encoding($false)
. (Join-Path $PSScriptRoot 'runtime-process.ps1')
$backendRoot = Split-Path -Parent $PSScriptRoot
$ports = @{ 'user-service' = 8084; 'submission-service' = 8083; 'problem-service' = 8085; 'contest-service' = 8082; 'coach-service' = 8087; 'assignment-service' = 8088; 'judge-service' = 8081; 'gateway' = 8080 }
if ($Port -eq 0) { $Port = $ports[$Service] }
if (-not $EnvFile) { $EnvFile = Join-Path $backendRoot '.env' }
if (-not $RuntimeDirectory) { $RuntimeDirectory = Join-Path $backendRoot ".runtime\services\$Service-$Port" }
$RuntimeDirectory = [IO.Path]::GetFullPath($RuntimeDirectory)
$statePath = Join-Path $RuntimeDirectory 'process.json'
$jarName = if ($Service -in @('submission-service', 'problem-service', 'contest-service', 'coach-service', 'assignment-service')) { "$Service-1.0-SNAPSHOT-exec.jar" } else { "$Service-1.0-SNAPSHOT.jar" }
if (-not $JarPath) { $JarPath = Join-Path $backendRoot "$Service\target\$jarName" }
$JarPath = [IO.Path]::GetFullPath($JarPath)
Import-CodingStarEnvironment $EnvFile
if ($Task -and $Task -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$') { throw 'Invalid task identity' }

function Get-ServiceStatus {
    $managed = Get-CodingStarManagedProcess $statePath $JarPath
    $listeners = @(Get-CodingStarListeners $Port)
    $state = if ($managed) { 'RUNNING' } elseif ($listeners.Count) { 'UNMANAGED' } else { 'STOPPED' }
    $result = [ordered]@{ service = $Service; port = $Port; process = $state; pid = $null; listenerOwned = $false;
        liveness = 'UNKNOWN'; readiness = 'UNKNOWN'; registration = 'UNKNOWN'; dependencies = 'UNKNOWN'; business = @{ status = 'NOT_CHECKED' }; logs = $RuntimeDirectory }
    if ($managed) {
        $result.pid = $managed.State.pid
        $result.listenerOwned = $listeners -contains $managed.State.pid
        if ($result.listenerOwned) {
            try { $result.liveness = (Invoke-CodingStarHttp $Port '/actuator/health/liveness').Data.status } catch { $result.liveness = 'UNAVAILABLE' }
            try { $result.readiness = (Invoke-CodingStarHttp $Port '/actuator/health/readiness').Data.status } catch { $result.readiness = 'UNAVAILABLE' }
            try {
                $snapshot = Invoke-CodingStarHttp $Port '/actuator/codingstar' $env:RUNTIME_TOKEN
                if ($snapshot.Status -eq 200 -and $snapshot.Data.pid -eq $managed.State.pid -and $snapshot.Data.instance -eq $managed.State.instance) {
                    $result.registration = $snapshot.Data.registration.state
                    $result.dependencies = $snapshot.Data.dependencies
                    $result.business = $snapshot.Data.business
                    $result.instance = $snapshot.Data.instance
                }
            } catch { $result.business = @{ status = 'UNAVAILABLE' } }
        }
    }
    return $result
}

if ($Action -eq 'build') {
    Push-Location $backendRoot
    try { & mvn -pl $Service -am package '-DskipTests' '-Djar.forceCreation=true'; exit $LASTEXITCODE } finally { Pop-Location }
}
if ($Action -in @('status', 'diagnose')) {
    $status = Get-ServiceStatus
    $status | ConvertTo-Json -Depth 12
    if ($Action -eq 'diagnose' -and ($status.process -ne 'RUNNING' -or -not $status.listenerOwned -or
            $status.readiness -ne 'UP' -or $status.registration -in @('UNKNOWN', 'UNAVAILABLE', 'NOT_FOUND') -or
            $status.dependencies -in @('DOWN', 'UNKNOWN', 'UNAVAILABLE') -or
            $status.business.status -eq 'UNAVAILABLE')) { exit 1 }
    exit 0
}
if ($Action -eq 'logs') {
    foreach ($path in Get-ChildItem -LiteralPath $RuntimeDirectory -Filter '*.log' -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime) {
        if ($Task) { Get-Content -LiteralPath $path.FullName -Tail 500 -Encoding UTF8 | Select-String -SimpleMatch $Task | ForEach-Object { $_.Line } }
        else { Get-Content -LiteralPath $path.FullName -Tail 80 -Encoding UTF8 }
    }
    exit 0
}
if ($Action -eq 'trace') {
    if ($Task -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$') { throw 'trace requires a safe task or submission identity' }
    $managed = Get-CodingStarManagedProcess $statePath $JarPath
    if (-not $managed -or (@(Get-CodingStarListeners $Port) -notcontains $managed.State.pid)) { throw 'No owned listener available' }
    $snapshot = Invoke-CodingStarHttp $Port ("/actuator/codingstar?task=$Task") $env:RUNTIME_TOKEN
    if ($snapshot.Status -ne 200 -or $snapshot.Data.instance -ne $managed.State.instance) { throw 'Runtime diagnostic identity was not verified' }
    $snapshot.Data | ConvertTo-Json -Depth 16
    exit 0
}
if ($Action -in @('stop', 'restart')) {
    $managed = Get-CodingStarManagedProcess $statePath $JarPath
    if ($managed) {
        if (@(Get-CodingStarListeners $Port) -notcontains $managed.State.pid) { throw 'Owned process has no verified listener; inspect logs before stopping it' }
        $snapshot = Invoke-CodingStarHttp $Port '/actuator/codingstar?identityOnly=true' $env:RUNTIME_TOKEN
        if ($snapshot.Status -ne 200 -or $snapshot.Data.pid -ne $managed.State.pid -or $snapshot.Data.instance -ne $managed.State.instance) {
            throw 'Runtime identity mismatch; refusing to stop this listener'
        }
        $stopped = Invoke-CodingStarHttp $Port '/actuator/shutdown' $env:RUNTIME_TOKEN $managed.State.instance -Post
        if ($stopped.Status -ne 200) { throw 'Graceful shutdown was rejected' }
        if (-not $managed.Process.WaitForExit($WaitSeconds * 1000)) { throw 'Drain deadline exceeded; process state retained for diagnosis. No forced termination performed.' }
        Remove-Item -LiteralPath $statePath
    } elseif (@(Get-CodingStarListeners $Port).Count) { throw 'Unmanaged listener; refusing to stop it' }
    if ($Action -eq 'stop') { @{ service = $Service; process = 'STOPPED'; port = $Port } | ConvertTo-Json; exit 0 }
    $Action = 'start'
}
if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) { throw "Build first: mvn -pl $Service -am package" }
if (@(Get-CodingStarListeners $Port).Count -or (Get-CodingStarManagedProcess $statePath $JarPath)) { throw 'Application or port is already occupied; inspect status before starting' }
$env:SERVER_PORT = [string]$Port
$env:SPRING_PROFILES_ACTIVE = 'runtime'
switch ($Service) {
    'contest-service' { $env:SUBMISSION_SERVICE_CALLER_ID = 'oj-contest' }
    'problem-service' { $env:SUBMISSION_SERVICE_CALLER_ID = 'oj-problem' }
}
if ($Action -eq 'serve') { & java -jar $JarPath; exit $LASTEXITCODE }
if (-not $env:RUNTIME_TOKEN -or $env:RUNTIME_TOKEN.Length -lt 24 -or $env:RUNTIME_TOKEN -like 'replace-with-*') { throw 'Managed startup requires a private RUNTIME_TOKEN of at least 24 characters' }
$heap = if ($env:JAVA_MAX_HEAP_MB) { [int]$env:JAVA_MAX_HEAP_MB } else { 256 }
if ($heap -lt 64 -or $heap -gt 4096) { throw 'JAVA_MAX_HEAP_MB must be between 64 and 4096' }
$drain = if ($env:RUNTIME_DRAIN_SECONDS) { [int]$env:RUNTIME_DRAIN_SECONDS } else { 30 }
if ($drain -lt 1 -or $drain -gt 60) { throw 'RUNTIME_DRAIN_SECONDS must be between 1 and 60' }
$env:RUNTIME_ENABLED = 'true'
$env:RUNTIME_INSTANCE_ID = [guid]::NewGuid().ToString('N')
$env:MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE = 'health,codingstar,metrics,shutdown'
$env:MANAGEMENT_ENDPOINT_SHUTDOWN_ACCESS = 'unrestricted'
$env:SERVER_SHUTDOWN = 'graceful'
$env:SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE = "$($drain)s"
$env:LOGGING_LEVEL_ROOT = 'INFO'
$env:DEBUG = 'false'
$env:TRACE = 'false'
New-Item -ItemType Directory -Path $RuntimeDirectory -Force | Out-Null
$process = Start-Process -FilePath (Get-Command java).Source -ArgumentList @('-Xms64m', "-Xmx$($heap)m", '-jar', "`"$JarPath`"") `
    -WorkingDirectory $backendRoot -WindowStyle Hidden -PassThru `
    -RedirectStandardOutput (Join-Path $RuntimeDirectory ("stdout-$($env:RUNTIME_INSTANCE_ID).log")) -RedirectStandardError (Join-Path $RuntimeDirectory ("stderr-$($env:RUNTIME_INSTANCE_ID).log"))
Write-CodingStarState $statePath @{ pid = $process.Id; startedAt = $process.StartTime.ToUniversalTime().ToString('o'); instance = $env:RUNTIME_INSTANCE_ID; port = $Port; service = $Service }
$deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
do {
    if ($process.HasExited) { throw 'Application exited during startup; inspect the private runtime logs' }
    $status = Get-ServiceStatus
    if ($status.listenerOwned -and $status.readiness -eq 'UP' -and $status.instance) { $status | ConvertTo-Json -Depth 12; exit 0 }
    Start-Sleep -Milliseconds 500
} while ([DateTime]::UtcNow -lt $deadline)
throw 'Application startup deadline exceeded; PID retained for diagnosis'
