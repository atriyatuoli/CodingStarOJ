[CmdletBinding()]
param(
    [ValidateSet('serve', 'sync-knowledge', 'search-knowledge')]
    [string]$Action = 'serve',
    [string]$Query = ''
)

$ErrorActionPreference = 'Stop'
$envPath = Join-Path $PSScriptRoot '.env'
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

$required = if ($Action -eq 'serve') { @('AGENT_API_TOKEN', 'LLM_BASE_URL', 'LLM_API_KEY', 'LLM_MODEL') } else { @('MILVUS_URI', 'MILVUS_TOKEN') }
foreach ($name in $required) {
    $value = [Environment]::GetEnvironmentVariable($name, 'Process')
    if ([string]::IsNullOrWhiteSpace($value) -or $value -like 'replace-with-*') {
        throw "$name is missing or still uses a placeholder in .env"
    }
}

$port = 0
if (-not [int]::TryParse($env:AGENT_PORT, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
    throw "AGENT_PORT must be between 1 and 65535"
}
$existingListeners = if ($Action -eq 'serve') { @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) } else { @() }
if ($existingListeners.Count -gt 0) {
    $owners = ($existingListeners | Select-Object -ExpandProperty OwningProcess -Unique) -join ', '
    throw "Agent port $port is already in use (PID $owners). Stop the existing CodingStarOJ Agent before starting another instance."
}

$python = (Get-Command python -CommandType Application -ErrorAction Stop).Source
$env:PYTHONIOENCODING = 'utf-8'
Push-Location $PSScriptRoot
try {
    switch ($Action) {
        'sync-knowledge' { & $python -m codingstar_agent.knowledge sync }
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
