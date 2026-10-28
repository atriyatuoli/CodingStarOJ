param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('user-service', 'submission-service', 'problem-service', 'contest-service', 'judge-service', 'gateway')]
    [string]$Service,
    [string]$EnvFile = '',
    [string]$JarPath = '',
    [ValidateRange(0, 65535)]
    [int]$Port = 0
)

$ErrorActionPreference = 'Stop'
$backendRoot = Split-Path -Parent $PSScriptRoot
if (-not $EnvFile) { $EnvFile = Join-Path $backendRoot '.env' }
if (Test-Path -LiteralPath $EnvFile) {
    foreach ($line in Get-Content -LiteralPath $EnvFile -Encoding UTF8) {
        if (-not $line.Trim() -or $line.TrimStart().StartsWith('#')) { continue }
        $parts = $line -split '=', 2
        if ($parts.Length -ne 2 -or $parts[0].Trim() -notmatch '^[A-Za-z_][A-Za-z0-9_]*$') {
            throw 'Environment file must contain literal KEY=VALUE lines'
        }
        $value = $parts[1].Trim()
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        [Environment]::SetEnvironmentVariable($parts[0].Trim(), $value, 'Process')
    }
}
$ports = @{ 'user-service' = 8084; 'submission-service' = 8083; 'problem-service' = 8085; 'contest-service' = 8082; 'judge-service' = 8081; 'gateway' = 8080 }
if ($Port -eq 0) { $Port = $ports[$Service] }
$env:SERVER_PORT = [string]$Port
$env:SPRING_PROFILES_ACTIVE = 'runtime'
$jarName = if ($Service -in @('submission-service', 'problem-service', 'contest-service')) { "$Service-1.0-SNAPSHOT-exec.jar" } else { "$Service-1.0-SNAPSHOT.jar" }
if (-not $JarPath) { $JarPath = Join-Path $backendRoot "$Service\target\$jarName" }
if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) {
    throw "Build first: mvn -pl $Service -am package"
}
& java -jar $JarPath
exit $LASTEXITCODE
