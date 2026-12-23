# Shared Windows process identity and literal environment handling. No command evaluation.
function Import-CodingStarEnvironment([string]$Path, [hashtable]$Selection = $null) {
    if (-not (Test-Path -LiteralPath $Path)) { return }
    foreach ($line in Get-Content -LiteralPath $Path -Encoding UTF8) {
        if (-not $line.Trim() -or $line.TrimStart().StartsWith('#')) { continue }
        $parts = $line -split '=', 2
        if ($parts.Length -ne 2 -or $parts[0].Trim() -notmatch '^[A-Za-z_][A-Za-z0-9_]*$') { throw 'Environment requires literal KEY=VALUE lines' }
        $value = $parts[1].Trim()
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        $key = $parts[0].Trim()
        # A launcher can inspect specific keys without exporting backend credentials to sibling processes.
        if ($null -eq $Selection) { [Environment]::SetEnvironmentVariable($key, $value, 'Process') }
        elseif ($Selection.ContainsKey($key)) { $Selection[$key] = $value }
    }
}

function Get-CodingStarManagedProcess([string]$StatePath, [string]$ExpectedCommand) {
    if (-not (Test-Path -LiteralPath $StatePath)) { return $null }
    try { $state = Get-Content -LiteralPath $StatePath -Raw -Encoding UTF8 | ConvertFrom-Json }
    catch { throw 'Invalid runtime state; inspect the local state file' }
    $running = Get-Process -Id $state.pid -ErrorAction SilentlyContinue
    if ($null -eq $running) { return $null }
    try {
        $started = $running.StartTime
        if ($null -eq $started -or $started.ToUniversalTime().ToString('o') -ne $state.startedAt) { return $null }
    } catch { return $null }
    $command = (Get-CimInstance Win32_Process -Filter "ProcessId=$($state.pid)").CommandLine
    if (-not $command -or $command -notmatch [regex]::Escape($ExpectedCommand)) { throw 'Recorded process identity does not match this application' }
    return @{ Process = $running; State = $state }
}

function Get-CodingStarListeners([int]$Port) {
    return @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique)
}

function Write-CodingStarState([string]$Path, $Value) {
    $temporary = $Path + '.new'
    $Value | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $temporary -Encoding UTF8
    Move-Item -LiteralPath $temporary -Destination $Path -Force
}

function Invoke-CodingStarHttp([int]$Port, [string]$Path, [string]$Token = '', [string]$Instance = '', [switch]$Post, [string]$TokenHeader = 'X-Runtime-Token') {
    Add-Type -AssemblyName System.Net.Http
    $handler = New-Object System.Net.Http.HttpClientHandler
    $handler.UseProxy = $false
    $handler.AllowAutoRedirect = $false
    $client = New-Object System.Net.Http.HttpClient($handler)
    $client.Timeout = [TimeSpan]::FromSeconds(4)
    try {
        if ($Token) { $null = $client.DefaultRequestHeaders.TryAddWithoutValidation($TokenHeader, $Token) }
        if ($Instance) { $null = $client.DefaultRequestHeaders.TryAddWithoutValidation('X-Runtime-Instance', $Instance) }
        $uri = "http://127.0.0.1:$Port$Path"
        if ($Post) {
            $body = New-Object System.Net.Http.StringContent('{}', [Text.Encoding]::UTF8, 'application/json')
            try { $response = $client.PostAsync($uri, $body).GetAwaiter().GetResult() } finally { $body.Dispose() }
        } else { $response = $client.GetAsync($uri).GetAwaiter().GetResult() }
        try {
            $content = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $data = $null
            try { $data = $content | ConvertFrom-Json } catch { }
            return @{ Status = [int]$response.StatusCode; Data = $data }
        } finally { $response.Dispose() }
    } finally { $client.Dispose(); $handler.Dispose() }
}
