param([string]$Vm = '192.168.100.130', [int]$Port = 13306)
$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot '.env'
function New-ProblemDbPassword {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [BitConverter]::ToString($bytes).Replace('-', '')
}
if (!(Test-Path -LiteralPath $envFile)) {
    @(
        "PROBLEM_MYSQL_HOST=$Vm"
        "PROBLEM_MYSQL_PORT=$Port"
        "PROBLEM_MYSQL_PASSWORD=$(New-ProblemDbPassword)"
        "MYSQL_ROOT_PASSWORD=$(New-ProblemDbPassword)"
    ) | Set-Content -LiteralPath $envFile -Encoding ASCII
}
$settings = Get-Content -LiteralPath $envFile
if ("PROBLEM_MYSQL_HOST=$Vm" -notin $settings -or "PROBLEM_MYSQL_PORT=$Port" -notin $settings) {
    throw 'Existing MySQL configuration targets a different endpoint.'
}
$endpoint = "tcp://${Vm}:2375"
docker --host $endpoint compose --env-file $envFile -f (Join-Path $PSScriptRoot 'compose.yaml') up -d --wait --wait-timeout 120
if ($LASTEXITCODE -ne 0) { throw 'MySQL did not become healthy.' }
docker --host $endpoint cp codingstar-problem-agent-mysql:/var/lib/mysql/ca.pem (Join-Path $PSScriptRoot 'ca.pem')
if ($LASTEXITCODE -ne 0) { throw 'Could not copy the MySQL public CA certificate.' }
# Initialize a separate replay-test schema through the container's local socket.
@'
CREATE DATABASE IF NOT EXISTS problem_agent_test CHARACTER SET utf8mb4;
GRANT ALL ON `problem_agent_test`.* TO 'problem_agent'@'%';
'@ | docker --host $endpoint exec -i codingstar-problem-agent-mysql sh -c 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot'
if ($LASTEXITCODE -ne 0) { throw 'Test schema initialization failed.' }
