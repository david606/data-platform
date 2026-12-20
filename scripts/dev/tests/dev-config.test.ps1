<#
.SYNOPSIS
    Windows-native validation for the Developer Edition dev scripts.

.DESCRIPTION
    Static parse + behavioural checks that run in Windows PowerShell 5.1 and
    PowerShell 7, with no WSL, Git Bash or bash required.

    What it covers (F1-02B1-R3):
      - R3-04  Windows drive-letter paths (C:\...) are treated as ONE path
               argument and never split on ':'.
      - R3-03  The compose entry point refuses application services, including
               when a file is renamed to look like infrastructure.
      - R3-02  Secret / .env.local writes apply and verify the ACL on the temp
               file before replacing the destination.

    What it does NOT do:
      - Start, stop or remove containers, or touch any volume.
      - Read or modify the real .env.local or deploy/compose/secrets.
        Every case works in an isolated temp directory with fake credentials.

.PARAMETER SkipDocker
    Skip the cases that call docker. Useful on a machine without Docker Desktop.

.EXAMPLE
    pwsh -NoProfile -File ./scripts/dev/tests/dev-config.test.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev\tests\dev-config.test.ps1
#>
[CmdletBinding()]
param(
    [switch]$SkipDocker
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$script:passes   = 0
$script:failures = 0
$script:skipped  = 0

function Pass { param([string]$M) Write-Host "PASS: $M"; $script:passes++ }
function Fail { param([string]$M) Write-Host "FAIL: $M" -ForegroundColor Red; $script:failures++ }
function Skip { param([string]$M) Write-Host "SKIP: $M" -ForegroundColor Yellow; $script:skipped++ }

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if ($Condition) { Pass $Message } else { Fail $Message }
}

function Assert-Equal {
    param([string]$Expected, [string]$Actual, [string]$Message)
    if ($Expected -eq $Actual) { Pass $Message }
    else { Fail "$Message (expected='$Expected' actual='$Actual')" }
}

$root    = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../..')).Path
$scripts = Join-Path $root 'scripts/dev'

Write-Host "Host: $([System.Environment]::OSVersion.VersionString)"
Write-Host "PowerShell: $($PSVersionTable.PSVersion)"
Write-Host "Repository: $root"

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 1. Static parse of every PowerShell script ==='
# ---------------------------------------------------------------------------
foreach ($file in @('compose.ps1', 'secrets-gen.ps1', 'config-check.ps1', 'env.ps1')) {
    $path = Join-Path $scripts $file
    if (-not (Test-Path -LiteralPath $path)) { Fail "missing script: $file"; continue }
    $tokens = $null
    $errors = $null
    [System.Management.Automation.Language.Parser]::ParseFile($path, [ref]$tokens, [ref]$errors) | Out-Null
    if ($errors.Count -eq 0) {
        Pass "$file parses without errors"
    } else {
        foreach ($e in $errors) { Fail "$file line $($e.Extent.StartLineNumber): $($e.Message)" }
    }
}

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 2. R3-04 drive-letter path handling ==='
# ---------------------------------------------------------------------------
# The splitter lives in a dot-sourceable library so this test exercises the real
# implementation rather than a copy or a re-parsed substring.
$helperPath = Join-Path $scripts 'lib/compose-files.ps1'
if (-not (Test-Path -LiteralPath $helperPath)) {
    Fail 'scripts/dev/lib/compose-files.ps1 is missing'
} else {
    . $helperPath
    Pass 'compose-files.ps1 dot-sources cleanly'

    $drivePath = 'C:\Users\dev\data platform\deploy\compose\compose.infrastructure.yaml'
    $split     = @(Split-ComposeFileList $drivePath)
    Assert-Equal '1' "$($split.Count)" 'a lone C:\ path yields exactly one entry'
    Assert-Equal $drivePath $split[0] 'the drive-letter path is not truncated'

    $two = @(Split-ComposeFileList 'C:\a b\one.yaml:D:\c d\two.yaml')
    Assert-Equal '2' "$($two.Count)" 'two drive-letter paths split into two entries'
    Assert-Equal 'C:\a b\one.yaml' $two[0] 'first drive path intact, spaces preserved'
    Assert-Equal 'D:\c d\two.yaml' $two[1] 'second drive path intact, spaces preserved'

    $relative = @(Split-ComposeFileList 'deploy/compose/a.yaml:deploy/compose/b.yaml')
    Assert-Equal '2' "$($relative.Count)" 'two relative paths split into two entries'

    $mixed = @(Split-ComposeFileList 'C:\x\a.yaml:deploy/compose/b.yaml')
    Assert-Equal '2' "$($mixed.Count)" 'mixed absolute/relative splits correctly'
    Assert-Equal 'C:\x\a.yaml' $mixed[0] 'absolute part keeps its drive letter'

    $forward = @(Split-ComposeFileList 'C:/x/a.yaml')
    Assert-Equal '1' "$($forward.Count)" 'forward-slash drive path yields one entry'

    $empty = @(Split-ComposeFileList '')
    Assert-Equal '0' "$($empty.Count)" 'empty value yields no entries'

    # Resolve-ComposePath must leave a drive path untouched and join relatives.
    $rooted = Resolve-ComposePath -Candidate 'C:\repo\x.yaml' -Root 'D:\root'
    Assert-Equal 'C:\repo\x.yaml' $rooted 'Resolve-ComposePath keeps an already-rooted path'

    $joined = Resolve-ComposePath -Candidate 'deploy/compose/x.yaml' -Root '/root'
    Assert-Equal '/root/deploy/compose/x.yaml' $joined 'Resolve-ComposePath joins a relative path'
}

# compose.ps1 must build an argument ARRAY, not a delimited string.
$composeSource = Get-Content -LiteralPath (Join-Path $scripts 'compose.ps1') -Raw
if ($composeSource -match '\$argList\s*\+=\s*@\(') {
    Pass 'compose.ps1 appends to an argument array with @(...)'
} else {
    Fail 'compose.ps1 does not build the argument list as an array'
}
if ($composeSource -match '\$argList\s*=\s*\$argList\s*\+') {
    Fail 'compose.ps1 concatenates the argument list as a string'
} else {
    Pass 'compose.ps1 does not string-concatenate the argument list'
}
if ($composeSource -match 'docker @argList') {
    Pass 'compose.ps1 splats the array (paths with spaces stay one argument)'
} else {
    Fail 'compose.ps1 does not splat an argument array'
}
if ($composeSource -match "Split-ComposeFileList") {
    Pass 'compose.ps1 uses the shared drive-letter-aware splitter'
} else {
    Fail 'compose.ps1 does not use the shared splitter'
}

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 3. R3-03 infrastructure boundary (static) ==='
# ---------------------------------------------------------------------------
$infra = @('mysql', 'kafka', 'kafka-topic-init', 'nacos', 'doris')
foreach ($svc in $infra) {
    if ($composeSource -match [regex]::Escape("'$svc'")) { Pass "allow-list contains infrastructure service $svc" }
    else { Fail "allow-list is missing infrastructure service $svc" }
}
$apps = @('gateway', 'identity', 'platform-management', 'ingestion', 'pipeline',
          'scheduler', 'task-control', 'worker-runtime', 'data-service')
foreach ($svc in $apps) {
    if ($composeSource -match "'$([regex]::Escape($svc))'") { Fail "allow-list must not contain application service $svc" }
    else { Pass "allow-list excludes application service $svc" }
}

# The boundary must be enforced by reading back the service set, not by name.
if ($composeSource -match 'config\s+--services') {
    Pass 'compose.ps1 validates the resolved service set (not the file name)'
} else {
    Fail 'compose.ps1 does not read back the resolved service set'
}

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 4. R3-02 ACL ordering (static) ==='
# ---------------------------------------------------------------------------
$secretsSource = Get-Content -LiteralPath (Join-Path $scripts 'secrets-gen.ps1') -Raw

if ($secretsSource -match 'function Protect-PrivateFile') {
    Pass 'secrets-gen.ps1 defines Protect-PrivateFile (set + verify)'
} else {
    Fail 'secrets-gen.ps1 lacks an ACL set+verify helper'
}
if ($secretsSource -match 'function Test-SecretAcl') {
    Pass 'secrets-gen.ps1 verifies the ACL by reading it back'
} else {
    Fail 'secrets-gen.ps1 does not verify the ACL'
}

# Ordering inside Write-SecretFile: create empty -> protect -> write -> move.
$wsIdx = $secretsSource.IndexOf('function Write-SecretFile')
if ($wsIdx -ge 0) {
    $wsBody = $secretsSource.Substring($wsIdx, [Math]::Min(2500, $secretsSource.Length - $wsIdx))
    $protectPos = $wsBody.IndexOf('Protect-PrivateFile')
    $writePos   = $wsBody.IndexOf('WriteAllText')
    $movePos    = $wsBody.IndexOf('Move-Item')
    if ($protectPos -lt 0 -or $writePos -lt 0 -or $movePos -lt 0) {
        Fail 'Write-SecretFile is missing one of protect/write/move'
    } else {
        Assert-True ($protectPos -lt $writePos) 'Write-SecretFile protects the temp file BEFORE writing content'
        Assert-True ($writePos -lt $movePos) 'Write-SecretFile writes content BEFORE replacing the destination'
    }
} else {
    Fail 'secrets-gen.ps1 lacks Write-SecretFile'
}

# Same ordering for the .env.local writer.
$envWriteIdx = $secretsSource.IndexOf('Cannot write .env.local')
if ($envWriteIdx -ge 0) {
    $envBody = $secretsSource.Substring([Math]::Max(0, $envWriteIdx - 1800), 1800)
    $pPos = $envBody.IndexOf('Protect-PrivateFile')
    $wPos = $envBody.IndexOf('WriteAllLines')
    $mPos = $envBody.IndexOf('Move-Item')
    if ($pPos -ge 0 -and $wPos -ge 0 -and $mPos -ge 0) {
        Assert-True ($pPos -lt $wPos) '.env.local temp file is protected BEFORE credentials are written'
        Assert-True ($wPos -lt $mPos) '.env.local is replaced only after the content is written'
    } else {
        Fail '.env.local writer does not follow protect/write/move ordering'
    }
} else {
    Fail 'cannot locate the .env.local writer in secrets-gen.ps1'
}

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 5. R3-01 credential adoption (static) ==='
# ---------------------------------------------------------------------------
if ($secretsSource -match 'function Get-EnvValueForSecret') {
    Pass 'secrets-gen.ps1 can read the .env.local value for a secret file'
} else {
    Fail 'secrets-gen.ps1 cannot adopt an existing .env.local password'
}
if ($secretsSource -match 'function Assert-GenerationAllowed') {
    Pass 'secrets-gen.ps1 gates new-password generation'
} else {
    Fail 'secrets-gen.ps1 can invent a password without a freshness check'
}
if ($secretsSource -match 'ConfirmFreshEnv') {
    Pass 'secrets-gen.ps1 exposes -ConfirmFreshEnv for explicit fresh-environment confirmation'
} else {
    Fail 'secrets-gen.ps1 lacks an explicit fresh-environment confirmation'
}
if ($secretsSource -match 'docker volume (rm|create|prune)') {
    Fail 'secrets-gen.ps1 contains a volume write operation'
} else {
    Pass 'secrets-gen.ps1 contains no volume write operation'
}

# ---------------------------------------------------------------------------
Write-Host ''
Write-Host '=== 6. R3-03 behavioural boundary (needs docker) ==='
# ---------------------------------------------------------------------------
if ($SkipDocker) {
    Skip 'docker cases skipped by -SkipDocker'
} elseif (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Skip 'docker CLI not available; behavioural boundary cases not executed'
} else {
    # Isolated temp repo with fake credentials; never the real secrets dir.
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("dp-r3-ps-" + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $tmp -Force | Out-Null
    try {
        Copy-Item -Recurse -LiteralPath (Join-Path $root 'scripts') -Destination (Join-Path $tmp 'scripts')
        Remove-Item -Recurse -Force -LiteralPath (Join-Path $tmp 'scripts/dev/tests') -ErrorAction SilentlyContinue
        Copy-Item -Recurse -LiteralPath (Join-Path $root 'deploy') -Destination (Join-Path $tmp 'deploy')
        Remove-Item -Recurse -Force -LiteralPath (Join-Path $tmp 'deploy/compose/secrets') -ErrorAction SilentlyContinue
        Remove-Item -Force -LiteralPath (Join-Path $tmp 'deploy/compose/.env') -ErrorAction SilentlyContinue

        # Fake .env.local: no real credential is read or written.
        $fakeEnv = @(
            'MYSQL_ROOT_PASSWORD=fake-root-not-real',
            'INGESTION_DB_PASSWORD=fake-ingestion',
            'PIPELINE_DB_PASSWORD=fake-pipeline',
            'TASK_CONTROL_DB_PASSWORD=fake-task',
            'WORKER_RUNTIME_DB_PASSWORD=fake-worker',
            'PLATFORM_MANAGEMENT_DB_PASSWORD=fake-pm',
            'DATA_SERVICE_DB_PASSWORD=fake-ds',
            'IDENTITY_GATEWAY_TOKEN=fake-gateway-token',
            'KAFKA_CLUSTER_ID=abcdefghijklmnopqrstuv',
            'NACOS_AUTH_ENABLE=false'
        )
        Set-Content -LiteralPath (Join-Path $tmp '.env.local') -Value $fakeEnv -Encoding ascii

        $composePs1 = Join-Path $tmp 'scripts/dev/compose.ps1'

        # Default entry: infrastructure only, and Nacos must be present.
        $services = & pwsh -NoProfile -File $composePs1 config --services 2>$null
        $code = $LASTEXITCODE
        Assert-Equal '0' "$code" 'compose.ps1 default entry resolves successfully'
        $flat = ($services -join ' ').Trim()
        foreach ($svc in @('mysql', 'kafka', 'kafka-topic-init', 'nacos')) {
            Assert-True ($flat -split '\s+' -contains $svc) "default entry includes infrastructure service $svc"
        }
        foreach ($svc in $apps) {
            Assert-True (-not ($flat -split '\s+' -contains $svc)) "default entry excludes application service $svc"
        }

        # DP_COMPOSE_FILE cannot replace the base file, even when renamed.
        $lookalike = Join-Path $tmp 'deploy/compose/infra-lookalike.yaml'
        Copy-Item -LiteralPath (Join-Path $tmp 'deploy/compose/compose.yaml') -Destination $lookalike
        $env:DP_COMPOSE_FILE = 'deploy/compose/compose.yaml'
        & pwsh -NoProfile -File $composePs1 config --quiet 2>$null | Out-Null
        Assert-True ($LASTEXITCODE -ne 0) 'DP_COMPOSE_FILE=compose.yaml is rejected'
        $env:DP_COMPOSE_FILE = 'deploy/compose/infra-lookalike.yaml'
        & pwsh -NoProfile -File $composePs1 config --quiet 2>$null | Out-Null
        Assert-True ($LASTEXITCODE -ne 0) 'a renamed application compose file is rejected'
        Remove-Item Env:\DP_COMPOSE_FILE -ErrorAction SilentlyContinue

        # DP_COMPOSE_EXTRA_FILES cannot smuggle application services in.
        $env:DP_COMPOSE_EXTRA_FILES = 'deploy/compose/infra-lookalike.yaml'
        & pwsh -NoProfile -File $composePs1 config --quiet 2>$null | Out-Null
        Assert-True ($LASTEXITCODE -ne 0) 'DP_COMPOSE_EXTRA_FILES with application services is rejected'
        Remove-Item Env:\DP_COMPOSE_EXTRA_FILES -ErrorAction SilentlyContinue

        # A drive-letter path with spaces must still work as one argument.
        $spaceDir = Join-Path ([System.IO.Path]::GetTempPath()) 'dp r3 space test'
        if (Test-Path -LiteralPath $spaceDir) { Remove-Item -Recurse -Force -LiteralPath $spaceDir }
        New-Item -ItemType Directory -Path $spaceDir -Force | Out-Null
        Copy-Item -Recurse -LiteralPath (Join-Path $tmp 'scripts') -Destination (Join-Path $spaceDir 'scripts')
        Copy-Item -Recurse -LiteralPath (Join-Path $tmp 'deploy') -Destination (Join-Path $spaceDir 'deploy')
        Copy-Item -LiteralPath (Join-Path $tmp '.env.local') -Destination (Join-Path $spaceDir '.env.local')
        $spaceCompose = Join-Path $spaceDir 'scripts/dev/compose.ps1'
        $spaceServices = & pwsh -NoProfile -File $spaceCompose config --services 2>$null
        Assert-Equal '0' "$LASTEXITCODE" 'compose.ps1 works from a path containing spaces'
        Assert-True (($spaceServices -join ' ') -match 'mysql') 'spaced path still resolves infrastructure services'
        Remove-Item -Recurse -Force -LiteralPath $spaceDir -ErrorAction SilentlyContinue
    } finally {
        Remove-Item -Recurse -Force -LiteralPath $tmp -ErrorAction SilentlyContinue
    }
}

# ---------------------------------------------------------------------------
Write-Host ''
if ($script:failures -gt 0) {
    Write-Host "dev-config PowerShell tests failed: $($script:failures) failure(s), $($script:passes) passed, $($script:skipped) skipped" -ForegroundColor Red
    exit 1
}
Write-Host "dev-config PowerShell tests passed: $($script:passes) passed, $($script:skipped) skipped"
exit 0
