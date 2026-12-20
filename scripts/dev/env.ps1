<#
.SYNOPSIS
    Load .env.local into the current PowerShell session (Windows).

.DESCRIPTION
    Native PowerShell counterpart of `source scripts/dev/env.sh`.
    Dot-source it so the variables land in your session:

        . ./scripts/dev/env.ps1

    Running it as `./scripts/dev/env.ps1` creates a child scope and the
    variables vanish when the script ends, so this script refuses that usage.

    Only allow-listed names are imported, mirroring the bash implementation.
#>
[CmdletBinding()]
param(
    [string]$RepoRoot
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# Detect whether the script was dot-sourced. $MyInvocation.InvocationName is '.'
# when dot-sourced and a path otherwise.
if ($MyInvocation.InvocationName -ne '.') {
    Write-Host 'This script must be dot-sourced, not executed:' -ForegroundColor Yellow
    Write-Host ''
    Write-Host '  . ./scripts/dev/env.ps1'
    Write-Host ''
    Write-Host 'Executing it would set variables in a child scope that exits immediately.'
    exit 1
}

if ($RepoRoot) {
    if (-not (Test-Path -LiteralPath $RepoRoot -PathType Container)) { throw "RepoRoot is not a directory: $RepoRoot" }
    $root = (Resolve-Path -LiteralPath $RepoRoot).Path
} else {
    $root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
}

$envFile = Join-Path $root '.env.local'

$allowedVars = @(
    'MYSQL_ROOT_PASSWORD', 'KAFKA_CLUSTER_ID', 'NACOS_AUTH_ENABLE', 'NACOS_NAMESPACE',
    'SPRING_PROFILES_ACTIVE', 'SERVER_PORT', 'NACOS_DISCOVERY_ENABLED', 'NACOS_SERVER_ADDR',
    'NACOS_USERNAME', 'NACOS_PASSWORD', 'KAFKA_BOOTSTRAP_SERVERS',
    'PLATFORM_MANAGEMENT_DB_PASSWORD', 'INGESTION_DB_PASSWORD', 'PIPELINE_DB_PASSWORD',
    'TASK_CONTROL_DB_PASSWORD', 'WORKER_RUNTIME_DB_PASSWORD', 'DATA_SERVICE_DB_PASSWORD',
    'IDENTITY_GATEWAY_TOKEN', 'IDENTITY_API_KEYS_YAML',
    'DORIS_ENABLED', 'DORIS_JDBC_URL', 'DORIS_USERNAME', 'DORIS_PASSWORD', 'DORIS_CONNECTION_TIMEOUT')

$requiredVars = @(
    'PLATFORM_MANAGEMENT_DB_PASSWORD', 'INGESTION_DB_PASSWORD', 'PIPELINE_DB_PASSWORD',
    'TASK_CONTROL_DB_PASSWORD', 'WORKER_RUNTIME_DB_PASSWORD', 'DATA_SERVICE_DB_PASSWORD',
    'IDENTITY_GATEWAY_TOKEN')

if (-not (Test-Path -LiteralPath $envFile)) {
    Write-Host "  [FAIL] Local config not found: .env.local" -ForegroundColor Red
    Write-Host '  Create it first: ./scripts/dev/secrets-gen.ps1'
    exit 1
}

$loaded = 0
foreach ($line in Get-Content -LiteralPath $envFile) {
    if ($line -match '^\s*(#|$)') { continue }
    if ($line -notmatch '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$') { continue }
    $name  = $Matches[1]
    $value = $Matches[2].Trim()
    if ($value -match '^"(.*)"$' -or $value -match "^'(.*)'$") { $value = $Matches[1] }
    if ($allowedVars -notcontains $name) {
        Write-Host "  [WARN] Ignoring unrecognised key in .env.local: $name" -ForegroundColor Yellow
        continue
    }
    Set-Item -Path "Env:$name" -Value $value
    $loaded++
}

$missing = 0
foreach ($v in $requiredVars) {
    $current = [System.Environment]::GetEnvironmentVariable($v)
    if ([string]::IsNullOrWhiteSpace($current)) {
        Write-Host "  [WARN] $v is not set (run ./scripts/dev/config-check.ps1)" -ForegroundColor Yellow
        $missing++
    }
}

if ($missing -eq 0) {
    Write-Host "  [ OK ] Loaded .env.local: $loaded entries, all required variables present"
} else {
    Write-Host "  [WARN] Loaded .env.local with $missing required variable(s) missing" -ForegroundColor Yellow
}
