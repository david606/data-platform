<#
.SYNOPSIS
    Validate the Developer Edition local configuration (Windows / PowerShell).

.DESCRIPTION
    Native PowerShell counterpart of scripts/dev/config-check.sh.
    Reports variable and file names only; never prints a value.

    Checks, mirroring the bash implementation:
      1. .env.local exists.
      2. .env.local and the secrets directory are git-ignored.
      3. Every required variable is present and non-empty.
      4. Every required secret file exists and is non-empty.
      5. Every credential in .env.local matches its secret file (the API key is
         compared by SHA-256, since .env.local holds the plaintext).
      6. Permissions/ACLs, reported honestly rather than assumed.

    A credential mismatch is a hard failure, not a warning: there is no way to
    tell from the files which value an existing MySQL data volume expects.

    Exit codes: 0 all checks pass, 1 at least one failure.
#>
[CmdletBinding()]
param(
    [switch]$Strict,
    [string]$RepoRoot
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

if ($RepoRoot) {
    if (-not (Test-Path -LiteralPath $RepoRoot -PathType Container)) { throw "RepoRoot is not a directory: $RepoRoot" }
    $root = (Resolve-Path -LiteralPath $RepoRoot).Path
} else {
    $root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
}

$envFile    = Join-Path $root '.env.local'
$secretsDir = Join-Path $root 'deploy/compose/secrets'

$script:failures = 0
$script:warnings = 0

function Write-Info { param([string]$M) Write-Host "  $M" }
function Write-Ok   { param([string]$M) Write-Host "  [ OK ] $M" }
function Write-Warn { param([string]$M) Write-Host "  [WARN] $M" -ForegroundColor Yellow; $script:warnings++ }
function Write-Fail { param([string]$M) Write-Host "  [FAIL] $M" -ForegroundColor Red; $script:failures++ }
function Write-Head { param([string]$M) Write-Host "`n$M" }

function Test-ValueValid {
    param([string]$Value)
    if ($null -eq $Value) { return $false }
    return ($Value.Trim().Length -gt 0)
}

function Test-SecretValid {
    param([string]$Name)
    $p = Join-Path $secretsDir $Name
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { return $false }
    return (Test-ValueValid (Get-Content -LiteralPath $p -Raw -ErrorAction SilentlyContinue))
}

function Get-Sha256Hex {
    param([string]$Text)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
        return -join ($sha.ComputeHash($bytes) | ForEach-Object { $_.ToString('x2') })
    } finally { $sha.Dispose() }
}

# Parse .env.local into an ordered dictionary (last definition wins, matching
# the bash implementation and Compose --env-file semantics).
function Read-EnvFile {
    param([string]$Path)
    $map = [ordered]@{}
    if (-not (Test-Path -LiteralPath $Path)) { return $map }
    foreach ($line in Get-Content -LiteralPath $Path) {
        if ($line -match '^\s*(#|$)') { continue }
        if ($line -notmatch '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$') { continue }
        $name  = $Matches[1]
        $value = $Matches[2].Trim()
        if ($value -match '^"(.*)"$' -or $value -match "^'(.*)'$") { $value = $Matches[1] }
        $map[$name] = $value
    }
    return $map
}

$requiredVars = @(
    'MYSQL_ROOT_PASSWORD',
    'PLATFORM_MANAGEMENT_DB_PASSWORD', 'INGESTION_DB_PASSWORD', 'PIPELINE_DB_PASSWORD',
    'TASK_CONTROL_DB_PASSWORD', 'WORKER_RUNTIME_DB_PASSWORD', 'DATA_SERVICE_DB_PASSWORD',
    'IDENTITY_GATEWAY_TOKEN')

# Variables that must equal their secret file byte for byte.
$mirroredVars = [ordered]@{
    'MYSQL_ROOT_PASSWORD'             = 'mysql_root_password'
    'PLATFORM_MANAGEMENT_DB_PASSWORD' = 'platform_management_db_password'
    'INGESTION_DB_PASSWORD'           = 'ingestion_db_password'
    'PIPELINE_DB_PASSWORD'            = 'pipeline_db_password'
    'TASK_CONTROL_DB_PASSWORD'        = 'task_control_db_password'
    'WORKER_RUNTIME_DB_PASSWORD'      = 'worker_runtime_db_password'
    'DATA_SERVICE_DB_PASSWORD'        = 'data_service_db_password'
    'IDENTITY_GATEWAY_TOKEN'          = 'identity_gateway_token'
}

$requiredSecrets = @(
    'mysql_root_password', 'ingestion_db_password', 'pipeline_db_password',
    'task_control_db_password', 'worker_runtime_db_password',
    'platform_management_db_password', 'data_service_db_password',
    'identity_gateway_token', 'identity_api_keys.yaml', 'nacos-server.env')

# --- 1. .env.local ---
Write-Head '1. Local config entry'
if (Test-Path -LiteralPath $envFile) { Write-Ok '.env.local exists' }
else { Write-Fail '.env.local is missing (copy .env.local.example to .env.local)' }

# --- 2. Git ignore coverage ---
Write-Head '2. Git ignore coverage'
$gitDir = git -C $root rev-parse --git-dir 2>$null
if ($LASTEXITCODE -eq 0 -and $gitDir) {
    git -C $root check-ignore -q $envFile 2>$null
    if ($LASTEXITCODE -eq 0) { Write-Ok '.env.local is git-ignored' }
    else { Write-Fail '.env.local is NOT git-ignored; a real secret file could be committed' }

    git -C $root check-ignore -q $secretsDir 2>$null
    if ($LASTEXITCODE -eq 0) { Write-Ok 'deploy/compose/secrets/ is git-ignored' }
    else { Write-Fail 'deploy/compose/secrets/ is NOT git-ignored' }

    $template = Join-Path $root '.env.local.example'
    if (Test-Path -LiteralPath $template) {
        git -C $root check-ignore -q $template 2>$null
        if ($LASTEXITCODE -eq 0) { Write-Fail '.env.local.example is git-ignored; the template cannot be shared' }
        else { Write-Ok '.env.local.example is trackable' }
    }
} else {
    Write-Warn 'Not a git work tree; ignore rules not verified'
}

# --- 3. Required variables ---
Write-Head '3. Required variables in .env.local'
$env = Read-EnvFile $envFile
if ($env.Count -gt 0 -or (Test-Path -LiteralPath $envFile)) {
    $dupes = @()
    $seen  = @{}
    foreach ($line in (Get-Content -LiteralPath $envFile -ErrorAction SilentlyContinue)) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=') {
            $k = $Matches[1]
            if ($seen.ContainsKey($k)) { $dupes += $k } else { $seen[$k] = 1 }
        }
    }
    if ($dupes.Count -gt 0) { $dupes | Select-Object -Unique | ForEach-Object { Write-Fail "Duplicate key in .env.local: $_" } }
    else { Write-Ok 'No duplicate keys' }

    foreach ($v in $requiredVars) {
        if ($env.Contains($v) -and (Test-ValueValid $env[$v])) { Write-Ok "$v is set" }
        else { Write-Fail "$v is missing or empty (set it in .env.local)" }
    }

    # The legacy alias is deliberately not imported, so read the raw file.
    $legacyLine = Get-Content -LiteralPath $envFile -ErrorAction SilentlyContinue |
        Where-Object { $_ -match '^\s*SPRING_DATASOURCE_PASSWORD\s*=(.*)$' } |
        Select-Object -Last 1
    if ($legacyLine -and $legacyLine -match '^\s*SPRING_DATASOURCE_PASSWORD\s*=(.*)$') {
        if (Test-ValueValid $Matches[1]) {
            Write-Fail 'SPRING_DATASOURCE_PASSWORD is set; use PIPELINE_DB_PASSWORD only (see F1-02B1)'
        }
    }
} else {
    Write-Fail 'Cannot check variables: .env.local missing'
}

# --- 4. Secret files ---
Write-Head '4. Secret files'
foreach ($s in $requiredSecrets) {
    if (Test-SecretValid $s) { Write-Ok "secrets/$s is present and non-empty" }
    else { Write-Fail "secrets/$s is missing or empty (run scripts/dev/secrets-gen.ps1)" }
}

$nacosAuth = if ($env.Contains('NACOS_AUTH_ENABLE')) { $env['NACOS_AUTH_ENABLE'].ToLower() } else { '' }
if ($nacosAuth -eq 'true') {
    foreach ($s in @('nacos_username', 'nacos_password')) {
        if (Test-SecretValid $s) { Write-Ok "secrets/$s is present (Nacos auth enabled)" }
        else { Write-Fail "secrets/$s is empty but NACOS_AUTH_ENABLE=true" }
    }
}

# --- 5. Consistency ---
Write-Head '5. .env.local vs secrets consistency'
$drift = 0
$checked = 0
foreach ($var in $mirroredVars.Keys) {
    $file = $mirroredVars[$var]
    $p = Join-Path $secretsDir $file
    if (-not (Test-Path -LiteralPath $p)) { continue }
    $checked++
    if (-not ($env.Contains($var) -and (Test-ValueValid $env[$var]))) { continue }
    $fileVal = (Get-Content -LiteralPath $p -Raw -ErrorAction SilentlyContinue).Trim()
    if ($env[$var] -ne $fileVal) {
        Write-Fail "$var differs from secrets/$file (host and container would use different credentials)"
        $drift++
    }
}
if ($drift -eq 0 -and $checked -gt 0) { Write-Ok "$checked credential(s) match their secret files" }

# The API key is compared by hash: .env.local holds the plaintext.
$apiKeysPath = Join-Path $secretsDir 'identity_api_keys.yaml'
if (Test-Path -LiteralPath $apiKeysPath) {
    $apiPlain = if ($env.Contains('IDENTITY_API_KEYS_YAML')) { $env['IDENTITY_API_KEYS_YAML'] } else { '' }
    if (Test-ValueValid $apiPlain) {
        if ($apiPlain -notmatch '^([^.]+)\.(.+)$') {
            Write-Fail 'IDENTITY_API_KEYS_YAML must be <keyId>.<secret>'
        } else {
            $keyId     = $Matches[1]
            $keySecret = $Matches[2]
            $expected  = Get-Sha256Hex -Text $keySecret
            $actual = $null
            $inBlock = $false
            foreach ($line in (Get-Content -LiteralPath $apiKeysPath -ErrorAction SilentlyContinue)) {
                if ($line -match 'key-id:\s*(\S+)') { $inBlock = ($Matches[1] -eq $keyId); continue }
                if ($inBlock -and $line -match 'secret-hash:\s*([0-9a-f]{64})') { $actual = $Matches[1]; break }
            }
            if (-not $actual) {
                Write-Fail "secrets/identity_api_keys.yaml has no entry for key id '$keyId'"
            } elseif ($expected -ne $actual) {
                Write-Fail 'IDENTITY_API_KEYS_YAML secret does not match the hash in secrets/identity_api_keys.yaml (API calls would be rejected)'
            } else {
                Write-Ok 'IDENTITY_API_KEYS_YAML matches secrets/identity_api_keys.yaml'
            }
        }
    } else {
        Write-Fail 'IDENTITY_API_KEYS_YAML is empty but secrets/identity_api_keys.yaml holds a key'
    }
}

if ($nacosAuth -eq 'true') {
    $nacosPairs = [ordered]@{ 'NACOS_USERNAME' = 'nacos_username'; 'NACOS_PASSWORD' = 'nacos_password' }
    foreach ($var in $nacosPairs.Keys) {
        $file = $nacosPairs[$var]
        $p = Join-Path $secretsDir $file
        if (-not (Test-Path -LiteralPath $p)) { continue }
        $envVal  = if ($env.Contains($var)) { $env[$var] } else { '' }
        $fileVal = (Get-Content -LiteralPath $p -Raw -ErrorAction SilentlyContinue).Trim()
        if (-not (Test-ValueValid $envVal)) {
            Write-Fail "$var is empty but NACOS_AUTH_ENABLE=true"
        } elseif ($envVal -ne $fileVal) {
            Write-Fail "$var differs from secrets/$file (Nacos auth is enabled)"
        } else {
            Write-Ok "$var matches secrets/$file"
        }
    }
}

# --- 6. Permissions ---
Write-Head '6. Permissions'
if ($IsWindows -or $env:OS -eq 'Windows_NT') {
    # Do not claim a POSIX check passed. Verify what NTFS can actually express:
    # that inheritance is disabled and only the current user holds access.
    $currentUser = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    $aclChecked  = 0
    $aclBad      = 0
    $targets     = @($envFile) + @(Get-ChildItem -LiteralPath $secretsDir -File -ErrorAction SilentlyContinue |
        ForEach-Object { $_.FullName })
    foreach ($target in $targets) {
        if (-not $target -or -not (Test-Path -LiteralPath $target)) { continue }
        try {
            $acl = Get-Acl -LiteralPath $target
            $aclChecked++
            if (-not $acl.AreAccessRulesProtected) {
                Write-Warn "$(Split-Path -Leaf $target): ACL inheritance is still enabled"
                $aclBad++
                continue
            }
            $foreign = @($acl.Access | Where-Object {
                $_.IdentityReference.Value -ne $currentUser -and
                $_.AccessControlType -eq 'Allow'
            })
            if ($foreign.Count -gt 0) {
                Write-Warn "$(Split-Path -Leaf $target): ACL grants access to other principals"
                $aclBad++
            }
        } catch {
            Write-Warn "Cannot read ACL for $(Split-Path -Leaf $target): $($_.Exception.Message)"
            $aclBad++
        }
    }
    if ($aclChecked -gt 0 -and $aclBad -eq 0) {
        Write-Ok "ACLs verified on $aclChecked file(s): inheritance disabled, current user only"
    }
    Write-Warn 'POSIX permission bits are not applicable on NTFS; mode 700/600 was NOT verified'
} else {
    $dirMode = (stat -c '%a' $secretsDir 2>$null)
    if (-not $dirMode) { $dirMode = (stat -f '%Lp' $secretsDir 2>$null) }
    if (Test-Path -LiteralPath $secretsDir) {
        if ($dirMode -eq '700') { Write-Ok 'secrets directory is 700' }
        else { Write-Warn "secrets directory mode is $dirMode, expected 700" }
    }
    foreach ($path in (Get-ChildItem -LiteralPath $secretsDir -File -ErrorAction SilentlyContinue)) {
        $mode = (stat -c '%a' $path.FullName 2>$null)
        if (-not $mode) { $mode = (stat -f '%Lp' $path.FullName 2>$null) }
        if ($mode -notin @('600', '400', '444', '644')) {
            Write-Warn "secrets/$($path.Name) mode is $mode (expected 600, or 444 for container mounts)"
        }
    }
    if (Test-Path -LiteralPath $envFile) {
        $envMode = (stat -c '%a' $envFile 2>$null)
        if (-not $envMode) { $envMode = (stat -f '%Lp' $envFile 2>$null) }
        if ($envMode -eq '600') { Write-Ok '.env.local is 600' }
        else { Write-Warn ".env.local mode is $envMode, expected 600" }
    }
}

# --- Summary ---
Write-Head 'Summary'
if ($script:failures -eq 0 -and ($script:warnings -eq 0 -or -not $Strict)) {
    Write-Ok "Configuration is usable (failures=$($script:failures) warnings=$($script:warnings))"
    exit 0
}
if ($script:failures -gt 0) {
    Write-Fail "Configuration check failed (failures=$($script:failures) warnings=$($script:warnings))"
    exit 1
}
Write-Fail "Configuration check failed under -Strict (warnings=$($script:warnings))"
exit 1
