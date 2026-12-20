<#
.SYNOPSIS
    Generate local Compose secrets and .env.local (Windows / PowerShell).

.DESCRIPTION
    Native PowerShell counterpart of scripts/dev/secrets-gen.sh. It must not
    require WSL, Git Bash or bash at all.

    Contract is identical to the bash version:
      - Idempotent by default: existing valid secrets are preserved untouched.
      - Only missing or unusable (empty/whitespace) files are generated.
      - Regenerating an existing secret requires -Force, which warns loudly
        because it breaks authentication against an existing MySQL data volume.
      - Every credential that a secret file backs is mirrored into .env.local,
        and a drift that cannot be resolved automatically fails the run.
      - Any write or ACL failure is fatal; the script never reports success for
        a partially applied configuration.
      - No secret value is ever printed.

    Windows has no POSIX permissions, so this script restricts access with an
    ACL instead and says so explicitly rather than claiming a mode was applied.

.PARAMETER Force
    Regenerate every secret, including existing ones. Destructive with an
    existing MySQL data volume.

.PARAMETER ConfirmFreshEnv
    Assert that no database has ever been provisioned here. Only consulted when
    neither .env.local nor the secret files hold a usable database password: a
    new password is generated only when the environment is provably new (no
    MySQL data volume) or this switch is given. Without either, the script fails
    closed instead of inventing credentials for an existing volume.

.PARAMETER RepoRoot
    Operate on this directory instead of the repository containing the script.
    Intended for isolated tests.

.EXAMPLE
    pwsh ./scripts/dev/secrets-gen.ps1
#>
[CmdletBinding()]
param(
    [switch]$Force,
    [switch]$ConfirmFreshEnv,
    [string]$RepoRoot
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# ---------------------------------------------------------------------------
# Locate repository root
# ---------------------------------------------------------------------------
if ($RepoRoot) {
    if (-not (Test-Path -LiteralPath $RepoRoot -PathType Container)) {
        throw "RepoRoot is not a directory: $RepoRoot"
    }
    $root = (Resolve-Path -LiteralPath $RepoRoot).Path
} else {
    $root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
}

$envFile    = Join-Path $root '.env.local'
$secretsDir = Join-Path $root 'deploy/compose/secrets'

# Variables that must be mirrored 1:1 between .env.local and a secret file.
# IDENTITY_API_KEYS_YAML is excluded on purpose: .env.local holds the plaintext
# while the file holds a SHA-256 hash, so equality never holds; it is reconciled
# by hash instead. NACOS_* are conditional on auth being enabled.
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

# Credentials baked into the MySQL data volume at first initialisation. Losing
# one is unrecoverable: the volume keeps the old password and the containers
# cannot authenticate. These get the strict fresh-environment gate.
$volumeBoundSecrets = @(
    'mysql_root_password', 'ingestion_db_password', 'pipeline_db_password',
    'task_control_db_password', 'worker_runtime_db_password',
    'platform_management_db_password', 'data_service_db_password')

# Named volume holding the MySQL data directory. Only ever listed, never
# created, removed or recreated by this script.
$mysqlVolume = 'data-platform-mysql-data'

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------
function Write-Info { param([string]$Message) Write-Host "  $Message" }
function Write-Ok   { param([string]$Message) Write-Host "  [ OK ] $Message" }
function Write-Warn { param([string]$Message) Write-Host "  [WARN] $Message" -ForegroundColor Yellow }
function Write-Fail { param([string]$Message) Write-Host "  [FAIL] $Message" -ForegroundColor Red }
function Write-Head { param([string]$Message) Write-Host "`n$Message" }

function New-RandomHex {
    # Cryptographically secure RNG; no openssl dependency on Windows.
    param([int]$Bytes = 24)
    $buffer = New-Object 'byte[]' $Bytes
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($buffer) } finally { $rng.Dispose() }
    return -join ($buffer | ForEach-Object { $_.ToString('x2') })
}

function Get-Sha256Hex {
    param([string]$Text)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
        $hash  = $sha.ComputeHash($bytes)
        return -join ($hash | ForEach-Object { $_.ToString('x2') })
    } finally { $sha.Dispose() }
}

function Test-ValueValid {
    param([string]$Value)
    if ($null -eq $Value) { return $false }
    return ($Value.Trim().Length -gt 0)
}

function Get-SecretPath { param([string]$Name) Join-Path $secretsDir $Name }

function Test-SecretValid {
    param([string]$Name)
    $path = Get-SecretPath $Name
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $false }
    return (Test-ValueValid (Get-Content -LiteralPath $path -Raw -ErrorAction SilentlyContinue))
}

function Set-SecretAcl {
    <#
      Restrict a secret file to the current user. POSIX modes do not exist on
      NTFS, so this is the native equivalent.

      Returns $false on failure. Callers must treat that as fatal: a secret left
      with inherited permissions is an exposure, and reporting success anyway
      would hide it.
    #>
    param([string]$Path)
    try {
        $acl = Get-Acl -LiteralPath $Path
        $acl.SetAccessRuleProtection($true, $false)   # disable inheritance
        # Remove inherited rules, then grant only the current user.
        foreach ($rule in @($acl.Access)) {
            $acl.RemoveAccessRule($rule) | Out-Null
        }
        $user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $grant = New-Object System.Security.AccessControl.FileSystemAccessRule(
            $user, 'FullControl', 'Allow')
        $acl.AddAccessRule($grant)
        Set-Acl -LiteralPath $Path -AclObject $acl
        return $true
    } catch {
        Write-Warn "Could not restrict ACL on $Path : $($_.Exception.Message)"
        return $false
    }
}

function Test-SecretAcl {
    <#
      Verify that the restriction actually took effect: inheritance disabled and
      no Allow rule for a principal other than the current user.

      Set-Acl can succeed while a parent policy or a filter driver re-applies
      inheritance, so the result is read back instead of assumed. This is what
      makes "set the ACL, then verify, then replace" a real ordering guarantee
      rather than a claim.
    #>
    param([string]$Path)
    try {
        $acl = Get-Acl -LiteralPath $Path
        if (-not $acl.AreAccessRulesProtected) { return $false }
        $user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $foreign = @($acl.Access | Where-Object {
            $_.AccessControlType -eq 'Allow' -and
            $_.IdentityReference.Value -ne $user
        })
        return ($foreign.Count -eq 0)
    } catch {
        return $false
    }
}

function Protect-PrivateFile {
    <#
      Apply AND verify the restriction on a file that is about to receive secret
      content. Returns $true only when the ACL was read back and matched.
    #>
    param([string]$Path)
    if (-not (Set-SecretAcl $Path)) { return $false }
    if (-not (Test-SecretAcl $Path)) {
        Write-Warn "ACL verification failed on $Path"
        return $false
    }
    return $true
}

function Write-SecretFile {
    <#
      Write atomically with the safe ordering:

        1. create the temp file EMPTY,
        2. apply and VERIFY the restrictive ACL on the temp file,
        3. only then write the secret content into it,
        4. rename over the destination.

      Writing the content first and fixing the ACL afterwards would leave a
      window in which the credential sits on disk with inherited permissions,
      and a crash inside that window would leave it there permanently. A failure
      at step 2/3 deletes the temp file and leaves the destination untouched.
    #>
    param([string]$Name, [string]$Content)
    $path = Get-SecretPath $Name
    $tmp  = "$path.tmp.$PID"

    try {
        # Step 1: create empty, no content yet.
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        $stream = [System.IO.File]::Create($tmp)
        $stream.Dispose()

        # Step 2: restrict and verify before any secret is written.
        if (-not (Protect-PrivateFile $tmp)) {
            throw "Cannot restrict ACL on temporary file for secret: $Name"
        }

        # Step 3: now the secret may be written.
        [System.IO.File]::WriteAllText($tmp, $Content, (New-Object System.Text.UTF8Encoding($false)))

        # Re-verify: an editor/hook/policy must not have widened it in between.
        if (-not (Test-SecretAcl $tmp)) {
            throw "ACL on temporary file for secret $Name was not preserved"
        }

        # Step 4: atomic replace.
        Move-Item -LiteralPath $tmp -Destination $path -Force
    } catch {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
        throw "Cannot write secret file: $Name ($($_.Exception.Message))"
    }
}

function Invoke-EnsureSecret {
    param([string]$Name, [int]$Bytes = 24, [switch]$VolumeBound)

    $existed = Test-Path -LiteralPath (Get-SecretPath $Name)

    if (-not $Force -and (Test-SecretValid $Name)) {
        Write-Info "kept     $Name"
        if (-not (Set-SecretAcl (Get-SecretPath $Name))) {
            throw "Cannot restrict ACL on existing secret: $Name"
        }
        return 'kept'
    }

    # Adopt the .env.local value before inventing a new one: it is what an
    # existing MySQL data volume was provisioned with.
    if (-not $Force) {
        $envValue = Get-EnvValueForSecret $Name
        if (Test-ValueValid $envValue) {
            if ($existed) {
                Write-Warn "Secret file $Name is unusable but .env.local holds a value; restoring it"
            } else {
                Write-Info "restored $Name (from .env.local)"
            }
            Write-SecretFile -Name $Name -Content $envValue
            return 'adopted'
        }
    }

    # Only volume-bound credentials need the freshness gate: rotating a local-only
    # token has no database to break.
    if ($VolumeBound) {
        if (-not (Assert-GenerationAllowed)) { throw "Refusing to generate a new value for: $Name" }
    }

    if ($existed -and -not $Force) {
        Write-Warn "Replacing unusable (empty) secret: $Name"
    }
    $value = New-RandomHex -Bytes $Bytes
    if (-not (Test-ValueValid $value)) { throw "Generator produced an empty value for: $Name" }
    Write-SecretFile -Name $Name -Content $value
    Write-Info "wrote    $Name"
    # Decide the counter from the state *before* the write.
    if ($existed) { return 'regenerated' }
    return 'created'
}

function Read-EnvFile {
    <#
      Parse .env.local into an ordered map. Mirrors the bash parser: last
      definition wins, quoted values are unwrapped, unknown keys are kept here
      (the caller decides what to do with them).
    #>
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

function Set-EnvKey {
    <#
      Rewrite one key in .env.local, leaving every other line untouched.
      Returns $true on success. Appends the key when it is absent.

      Same ordering as Write-SecretFile: the temp file is created empty, its ACL
      is applied and verified, and only then is the content (which contains
      every credential in the file) written. On any failure the temp file is
      removed and the original .env.local keeps its content and its ACL.
    #>
    param([string]$Path, [string]$Key, [string]$Value)

    if (-not (Test-Path -LiteralPath $Path)) { return $false }

    $lines = @(Get-Content -LiteralPath $Path)
    $found = $false
    $out   = New-Object System.Collections.Generic.List[string]
    foreach ($line in $lines) {
        if ($line -match "^\s*$([regex]::Escape($Key))\s*=") {
            $out.Add("$Key=$Value")
            $found = $true
        } else {
            $out.Add($line)
        }
    }
    if (-not $found) { $out.Add("$Key=$Value") }

    $tmp = "$Path.tmp.$PID"
    try {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        $stream = [System.IO.File]::Create($tmp)
        $stream.Dispose()

        if (-not (Protect-PrivateFile $tmp)) { return $false }

        [System.IO.File]::WriteAllLines($tmp, $out, (New-Object System.Text.UTF8Encoding($false)))

        if (-not (Test-SecretAcl $tmp)) { return $false }

        Move-Item -LiteralPath $tmp -Destination $Path -Force
    } catch {
        return $false
    } finally {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
    }
    return $true
}

function Get-EnvValueForSecret {
    <#
      The .env.local value backing a secret file name, or $null. .env.local is
      the authoritative record of what an existing MySQL data volume was
      provisioned with, so it must be consulted before any password is invented.
    #>
    param([string]$SecretName)
    if (-not (Test-Path -LiteralPath $envFile)) { return $null }
    $map = Read-EnvFile $envFile
    foreach ($var in $mirroredVars.Keys) {
        if ($mirroredVars[$var] -eq $SecretName) {
            if ($map.Contains($var) -and (Test-ValueValid $map[$var])) { return $map[$var] }
            return $null
        }
    }
    if ($SecretName -eq 'nacos_password') {
        if ($map.Contains('NACOS_PASSWORD') -and (Test-ValueValid $map['NACOS_PASSWORD'])) { return $map['NACOS_PASSWORD'] }
    }
    if ($SecretName -eq 'nacos_username') {
        if ($map.Contains('NACOS_USERNAME') -and (Test-ValueValid $map['NACOS_USERNAME'])) { return $map['NACOS_USERNAME'] }
    }
    return $null
}

function Get-MysqlVolumeState {
    <#
      absent   the volume does not exist, so no account can be baked in
      present  a volume exists and may hold accounts created with older passwords
      unknown  docker is missing or its daemon is unreachable

      Only 'docker volume ls' is used: read-only, and nothing is created,
      removed or recreated.
    #>
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { return 'unknown' }
    try {
        $listing = & docker volume ls --format '{{.Name}}' 2>$null
        if ($LASTEXITCODE -ne 0) { return 'unknown' }
    } catch {
        return 'unknown'
    }
    if (@($listing) -contains $mysqlVolume) { return 'present' }
    return 'absent'
}

function Assert-GenerationAllowed {
    <#
      Freshness must be demonstrated (no MySQL volume) or explicitly asserted
      (-ConfirmFreshEnv). Anything else fails closed: an existing volume whose
      password nobody remembers is a human problem, not something to paper over
      by inventing a credential that cannot possibly authenticate.
    #>
    if ($Force) { return $true }
    if ($ConfirmFreshEnv) { return $true }

    switch (Get-MysqlVolumeState) {
        'absent' {
            Write-Info 'no MySQL data volume found; treating this as a fresh environment'
            return $true
        }
        'present' {
            Write-Fail "No usable database password in .env.local or deploy/compose/secrets/,"
            Write-Fail "  but the MySQL data volume '$mysqlVolume' already exists."
            Write-Fail '  Its accounts were created with passwords that cannot be recovered here.'
            Write-Fail '  Restore the previous .env.local / secrets, or pass -ConfirmFreshEnv'
            Write-Fail '  if the volume holds no data you need. Refusing to invent credentials.'
            return $false
        }
        default {
            Write-Fail 'No usable database password in .env.local or deploy/compose/secrets/,'
            Write-Fail '  and the MySQL data volume state could not be determined'
            Write-Fail '  (docker unavailable or daemon unreachable).'
            Write-Fail '  Pass -ConfirmFreshEnv to assert that this is a new environment.'
            return $false
        }
    }
}

# ---------------------------------------------------------------------------
# Generation
# ---------------------------------------------------------------------------
Write-Head 'Local secrets'
if (-not (Test-Path -LiteralPath $secretsDir)) {
    New-Item -ItemType Directory -Path $secretsDir -Force | Out-Null
}
Write-Info "Target: deploy/compose/secrets"

$created = 0; $kept = 0; $regenerated = 0; $adopted = 0
$writtenSecrets = @()

function Add-Result {
    param([string]$Outcome)
    switch ($Outcome) {
        'created'     { $script:created++ }
        'kept'        { $script:kept++ }
        'regenerated' { $script:regenerated++ }
        'adopted'     { $script:adopted++ }
    }
}

# Fail closed before writing anything if a password would have to be invented
# for a database whose state cannot be proven fresh.
$needFreshCheck = @($volumeBoundSecrets | Where-Object {
    -not (Test-SecretValid $_) -and -not (Test-ValueValid (Get-EnvValueForSecret $_))
})
if ($needFreshCheck.Count -gt 0 -and -not $Force) {
    Write-Head 'Fresh environment check'
    Write-Info "no credential available for: $($needFreshCheck -join ' ')"
    if (-not (Assert-GenerationAllowed)) {
        Write-Fail 'Refusing to invent database credentials.'
        exit 1
    }
}

foreach ($name in @(
    'mysql_root_password', 'ingestion_db_password', 'pipeline_db_password',
    'task_control_db_password', 'worker_runtime_db_password',
    'platform_management_db_password', 'data_service_db_password')) {
    $outcome = Invoke-EnsureSecret -Name $name -Bytes 24 -VolumeBound
    Add-Result $outcome
    if ($outcome -ne 'kept' -and $outcome -ne 'adopted') { $writtenSecrets += $name }
}

foreach ($name in @('nacos_password', 'identity_gateway_token')) {
    $outcome = Invoke-EnsureSecret -Name $name -Bytes 24
    Add-Result $outcome
    if ($outcome -ne 'kept' -and $outcome -ne 'adopted') { $writtenSecrets += $name }
}

# Fixed identifier, not a secret, but mounted as a file.
if (-not $Force -and (Test-SecretValid 'nacos_username')) {
    Write-Info 'kept     nacos_username'
    $kept++
    if (-not (Set-SecretAcl (Get-SecretPath 'nacos_username'))) {
        Write-Fail 'Cannot restrict ACL on nacos_username'
        exit 1
    }
} else {
    $existed = Test-Path -LiteralPath (Get-SecretPath 'nacos_username')
    # Prefer the identifier already recorded in .env.local (same rule as the
    # passwords: existing configuration is authoritative).
    $nacosUser = $null
    if (-not $Force) { $nacosUser = Get-EnvValueForSecret 'nacos_username' }
    if (-not (Test-ValueValid $nacosUser)) { $nacosUser = 'local_nacos' }
    Write-SecretFile -Name 'nacos_username' -Content $nacosUser
    Write-Info 'wrote    nacos_username'
    if ($existed) { $regenerated++ } else { $created++ }
    $writtenSecrets += 'nacos_username'
}

# Nacos server env
if (-not $Force -and (Test-SecretValid 'nacos-server.env')) {
    Write-Info 'kept     nacos-server.env'
    $kept++
    if (-not (Set-SecretAcl (Get-SecretPath 'nacos-server.env'))) {
        Write-Fail 'Cannot restrict ACL on nacos-server.env'
        exit 1
    }
} else {
    $existed  = Test-Path -LiteralPath (Get-SecretPath 'nacos-server.env')
    $token    = New-RandomHex -Bytes 48
    $identity = New-RandomHex -Bytes 24
    $content  = "NACOS_AUTH_TOKEN=$token`nNACOS_AUTH_IDENTITY_KEY=nacosServerIdentity`nNACOS_AUTH_IDENTITY_VALUE=$identity`n"
    Write-SecretFile -Name 'nacos-server.env' -Content $content
    Write-Info 'wrote    nacos-server.env'
    if ($existed) { $regenerated++ } else { $created++ }
    $writtenSecrets += 'nacos-server.env'
}

# Local development API key (hash stored, plaintext goes to .env.local only)
$localKeyId  = 'local-dev-key'
$localCaller = 'local-dev-caller'
$apiKeysFile = 'identity_api_keys.yaml'
$apiKeyPlain = $null

$apiKeysPath = Get-SecretPath $apiKeysFile
$apiKeysValid = $false
if (Test-Path -LiteralPath $apiKeysPath) {
    $existing = Get-Content -LiteralPath $apiKeysPath -Raw -ErrorAction SilentlyContinue
    if ($existing -match 'key-id:' -and $existing -match 'secret-hash: [0-9a-f]{64}') {
        $apiKeysValid = $true
    }
}

function Write-ApiKeysFile {
    param([string]$Secret)
    $hash = Get-Sha256Hex -Text $Secret
    $content = "identity:`n  api-keys:`n    - key-id: $localKeyId`n      caller-id: $localCaller`n      secret-hash: $hash`n      enabled: true`n      expires-at: 2037-12-31T00:00:00Z`n"
    Write-SecretFile -Name $apiKeysFile -Content $content
}

function Get-ApiKeyPlaintextFromEnv {
    <# Returns the secret part of "<keyId>.<secret>" from .env.local, or $null. #>
    if (-not (Test-Path -LiteralPath $envFile)) { return $null }
    $map = Read-EnvFile $envFile
    if (-not $map.Contains('IDENTITY_API_KEYS_YAML')) { return $null }
    $value = $map['IDENTITY_API_KEYS_YAML']
    if ($value -like "$localKeyId.*") { return $value.Substring($localKeyId.Length + 1) }
    return $null
}

if (-not $Force -and $apiKeysValid) {
    Write-Info "kept     $apiKeysFile"
    $kept++
    if (-not (Set-SecretAcl $apiKeysPath)) {
        Write-Fail "Cannot restrict ACL on $apiKeysFile"
        exit 1
    }
    # Reconcile the plaintext with the stored hash. Without this, deleting
    # .env.local would leave an empty IDENTITY_API_KEYS_YAML and every API call
    # would be rejected.
    $recovered = Get-ApiKeyPlaintextFromEnv
    if (Test-ValueValid $recovered) {
        $expected = Get-Sha256Hex -Text $recovered
        $actual = (Select-String -LiteralPath $apiKeysPath -Pattern 'secret-hash:\s*([0-9a-f]{64})' |
            Select-Object -First 1).Matches[0].Groups[1].Value
        if ($expected -eq $actual) {
            $apiKeyPlain = "$localKeyId.$recovered"
        } else {
            Write-Warn "$localKeyId in .env.local does not match secrets/$apiKeysFile"
            Write-Warn '  Re-hashing the .env.local key so host and container agree.'
            Write-ApiKeysFile -Secret $recovered
            Write-Info "updated  $apiKeysFile (re-hashed the .env.local key)"
            $apiKeyPlain = "$localKeyId.$recovered"
            $writtenSecrets += $apiKeysFile
        }
    } else {
        $apiSecret = New-RandomHex -Bytes 32
        Write-Warn "No plaintext for $localKeyId is available; re-issuing the API key"
        Write-Warn '  Any client still using the previous key must be updated.'
        Write-ApiKeysFile -Secret $apiSecret
        Write-Info "updated  $apiKeysFile (re-issued)"
        $apiKeyPlain = "$localKeyId.$apiSecret"
        $writtenSecrets += $apiKeysFile
    }
} else {
    $existed = Test-Path -LiteralPath $apiKeysPath
    # Keep the developer's existing plaintext when only the file is missing.
    $recovered = $null
    if (-not $Force) { $recovered = Get-ApiKeyPlaintextFromEnv }
    if (Test-ValueValid $recovered) {
        Write-ApiKeysFile -Secret $recovered
        Write-Info "wrote    $apiKeysFile (re-hashed existing .env.local key)"
        $apiKeyPlain = "$localKeyId.$recovered"
    } else {
        $apiSecret = New-RandomHex -Bytes 32
        Write-ApiKeysFile -Secret $apiSecret
        Write-Info "wrote    $apiKeysFile"
        $apiKeyPlain = "$localKeyId.$apiSecret"
    }
    if ($existed) { $regenerated++ } else { $created++ }
    $writtenSecrets += $apiKeysFile
}

# Doris placeholder (local root has no password today)
$dorisPath = Get-SecretPath 'platform.doris.datasource.password'
if (-not (Test-Path -LiteralPath $dorisPath)) {
    Write-SecretFile -Name 'platform.doris.datasource.password' -Content ''
    Write-Info 'wrote    platform.doris.datasource.password (empty by design: local Doris root has no password)'
}

# ---------------------------------------------------------------------------
# .env.local
# ---------------------------------------------------------------------------
Write-Head 'Local config entry'

function Read-SecretValue {
    param([string]$Name)
    $p = Get-SecretPath $Name
    if (-not (Test-Path -LiteralPath $p)) { return '' }
    return (Get-Content -LiteralPath $p -Raw -ErrorAction SilentlyContinue).Trim()
}

if ((Test-Path -LiteralPath $envFile) -and -not $Force) {
    Write-Info 'kept     .env.local (existing file is authoritative)'
} else {
    $lines = @(
        '# Developer Edition -- single local config entry.',
        '#',
        '# Generated by scripts/dev/secrets-gen.ps1. Git-ignored; never commit this file.',
        '# Every value below is local-only. Regenerating requires -Force, which will',
        '# break authentication against an existing MySQL data volume.',
        '#',
        '# Load it in a session:  . ./scripts/dev/env.ps1',
        '# Check it:              ./scripts/dev/config-check.ps1',
        '# Use with Compose:      docker compose --env-file .env.local ...',
        '',
        '# --- Infrastructure (Compose only) ---',
        "MYSQL_ROOT_PASSWORD=$(Read-SecretValue 'mysql_root_password')",
        'KAFKA_CLUSTER_ID=abcdefghijklmnopqrstuv',
        'NACOS_AUTH_ENABLE=false',
        'NACOS_NAMESPACE=',
        '',
        '# --- Shared service settings (host mode) ---',
        'SPRING_PROFILES_ACTIVE=local',
        'NACOS_DISCOVERY_ENABLED=true',
        'NACOS_SERVER_ADDR=127.0.0.1:8848',
        'KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092',
        'NACOS_USERNAME=',
        'NACOS_PASSWORD=',
        '',
        '# --- Per-service database passwords ---',
        "PLATFORM_MANAGEMENT_DB_PASSWORD=$(Read-SecretValue 'platform_management_db_password')",
        "INGESTION_DB_PASSWORD=$(Read-SecretValue 'ingestion_db_password')",
        "PIPELINE_DB_PASSWORD=$(Read-SecretValue 'pipeline_db_password')",
        "TASK_CONTROL_DB_PASSWORD=$(Read-SecretValue 'task_control_db_password')",
        "WORKER_RUNTIME_DB_PASSWORD=$(Read-SecretValue 'worker_runtime_db_password')",
        "DATA_SERVICE_DB_PASSWORD=$(Read-SecretValue 'data_service_db_password')",
        '',
        '# --- Service-to-service and API credentials ---',
        "IDENTITY_GATEWAY_TOKEN=$(Read-SecretValue 'identity_gateway_token')",
        "IDENTITY_API_KEYS_YAML=$apiKeyPlain",
        '',
        '# --- Doris (optional; local must not imply a fixed LAN address) ---',
        'DORIS_ENABLED=false',
        'DORIS_JDBC_URL=',
        'DORIS_USERNAME=',
        'DORIS_PASSWORD=',
        'DORIS_CONNECTION_TIMEOUT=5000'
    )
    $tmp = "$envFile.tmp.$PID"
    try {
        # Safe ordering: create empty, restrict+verify ACL, then write the
        # credentials, then replace. .env.local therefore never exists on disk
        # with inherited permissions holding secret content.
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        $stream = [System.IO.File]::Create($tmp)
        $stream.Dispose()

        if (-not (Protect-PrivateFile $tmp)) { throw 'Cannot restrict ACL on temporary .env.local' }

        [System.IO.File]::WriteAllLines($tmp, $lines, (New-Object System.Text.UTF8Encoding($false)))

        if (-not (Test-SecretAcl $tmp)) { throw 'ACL on temporary .env.local was not preserved' }

        Move-Item -LiteralPath $tmp -Destination $envFile -Force
    } catch {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
        throw "Cannot write .env.local ($($_.Exception.Message))"
    }
    Write-Info 'wrote    .env.local'
}

# ---------------------------------------------------------------------------
# Mirror every credential into .env.local and fail closed on drift
#
# This is the block the bash version already had. Without it, a regenerated
# secret leaves .env.local stale and host processes authenticate differently
# from containers.
# ---------------------------------------------------------------------------
$envSyncFailed = 0

if (Test-Path -LiteralPath $envFile) {
    $envMap = Read-EnvFile $envFile

    # API key first: it is reconciled by hash, not by equality.
    $envApiKey = if ($envMap.Contains('IDENTITY_API_KEYS_YAML')) { $envMap['IDENTITY_API_KEYS_YAML'] } else { '' }
    if (-not (Test-ValueValid $envApiKey)) {
        if (Test-ValueValid $apiKeyPlain) {
            if (Set-EnvKey -Path $envFile -Key 'IDENTITY_API_KEYS_YAML' -Value $apiKeyPlain) {
                Write-Info 'updated  .env.local (IDENTITY_API_KEYS_YAML)'
            } else {
                Write-Fail 'Cannot update IDENTITY_API_KEYS_YAML in .env.local'
                $envSyncFailed++
            }
        } else {
            Write-Fail 'IDENTITY_API_KEYS_YAML is empty in .env.local but the secret file has a key'
            Write-Fail '  Delete .env.local and re-run, or pass -Force to re-issue the key.'
            $envSyncFailed++
        }
    } elseif ((Test-ValueValid $apiKeyPlain) -and $envApiKey -ne $apiKeyPlain) {
        if (Set-EnvKey -Path $envFile -Key 'IDENTITY_API_KEYS_YAML' -Value $apiKeyPlain) {
            Write-Info 'updated  .env.local (IDENTITY_API_KEYS_YAML <- secret file)'
        } else {
            Write-Fail 'Cannot update IDENTITY_API_KEYS_YAML in .env.local'
            $envSyncFailed++
        }
    }

    foreach ($var in $mirroredVars.Keys) {
        $fileName = $mirroredVars[$var]
        $p = Get-SecretPath $fileName
        if (-not (Test-Path -LiteralPath $p)) { continue }
        $envVal  = if ($envMap.Contains($var)) { $envMap[$var] } else { '' }
        $fileVal = (Get-Content -LiteralPath $p -Raw -ErrorAction SilentlyContinue).Trim()
        $rewritten = $writtenSecrets -contains $fileName

        if ($rewritten) {
            if ($envVal -ne $fileVal) {
                if (Set-EnvKey -Path $envFile -Key $var -Value $fileVal) {
                    Write-Info "updated  .env.local ($var <- secrets/$fileName)"
                } else {
                    Write-Fail "Cannot update $var in .env.local"
                    $envSyncFailed++
                }
            }
        } elseif (-not (Test-ValueValid $envVal)) {
            if (Set-EnvKey -Path $envFile -Key $var -Value $fileVal) {
                Write-Info "updated  .env.local ($var <- secrets/$fileName)"
            } else {
                Write-Fail "Cannot update $var in .env.local"
                $envSyncFailed++
            }
        } elseif ($envVal -ne $fileVal) {
            Write-Fail "Drift: $var in .env.local differs from secrets/$fileName"
            Write-Fail '  Refusing to choose. Align them by hand, or pass -Force to rotate both'
            Write-Fail '  (which invalidates the existing MySQL data volume).'
            $envSyncFailed++
        }
    }

    # Nacos credentials matter only once authentication is enabled.
    $nacosAuth = if ($envMap.Contains('NACOS_AUTH_ENABLE')) { $envMap['NACOS_AUTH_ENABLE'].ToLower() } else { '' }
    if ($nacosAuth -eq 'true') {
        $nacosPairs = [ordered]@{ 'NACOS_USERNAME' = 'nacos_username'; 'NACOS_PASSWORD' = 'nacos_password' }
        foreach ($var in $nacosPairs.Keys) {
            $fileName = $nacosPairs[$var]
            if (-not (Test-SecretValid $fileName)) {
                Write-Fail "NACOS_AUTH_ENABLE=true but secrets/$fileName is empty"
                $envSyncFailed++
                continue
            }
            $envVal  = if ($envMap.Contains($var)) { $envMap[$var] } else { '' }
            $fileVal = (Get-Content -LiteralPath (Get-SecretPath $fileName) -Raw -ErrorAction SilentlyContinue).Trim()
            if ($envVal -ne $fileVal) {
                if (Set-EnvKey -Path $envFile -Key $var -Value $fileVal) {
                    Write-Info "updated  .env.local ($var <- secrets/$fileName)"
                } else {
                    Write-Fail "Cannot update $var in .env.local"
                    $envSyncFailed++
                }
            }
        }
    }
}

if ($envSyncFailed -gt 0) {
    Write-Fail '.env.local could not be brought into agreement with deploy/compose/secrets/'
    Write-Fail 'Host processes and containers would authenticate with different credentials.'
    exit 1
}

# ---------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------
Write-Head 'Summary'
Write-Info "created=$created kept=$kept regenerated=$regenerated adopted=$adopted"

if ($Force -and $regenerated -gt 0) {
    Write-Warn 'Secrets were regenerated. An existing MySQL data volume still holds the'
    Write-Warn 'old passwords and will reject these credentials. Recreate the volume'
    Write-Warn 'before starting containers, or restore the previous secrets.'
}

$missing = @($requiredSecrets | Where-Object { -not (Test-SecretValid $_) })
if ($missing.Count -gt 0) {
    $missing | ForEach-Object { Write-Fail "Required secret is missing or empty after generation: $_" }
    exit 1
}

Write-Ok 'All required local secrets are present and non-empty'
Write-Info 'Next: ./scripts/dev/config-check.ps1'
exit 0
