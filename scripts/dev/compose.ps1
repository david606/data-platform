<#
.SYNOPSIS
    Run Docker Compose with the Developer Edition local config (Windows).

.DESCRIPTION
    Compose does NOT read .env.local automatically: it looks for a file named
    `.env` next to the compose file. This wrapper passes --env-file explicitly,
    matching scripts/dev/compose.sh.

    Infrastructure only. The nine application services run on the host with
    JDK 21 and must never be started as containers from this entry point. Three
    layers enforce that, identically to the bash version:

      1. The base file set is a FIXED single file
         (deploy/compose/compose.infrastructure.yaml). DP_COMPOSE_FILE is
         rejected unless it names that exact file, so the boundary cannot be
         swapped out for compose.yaml.
      2. Extra files are opt-in via DP_COMPOSE_EXTRA_FILES, but are not trusted
         by name: the resolved service set is read back from Compose and every
         service must be on the infrastructure allow-list.
      3. The check is by service name, so renaming a file to something innocuous
         does not help.

    Nacos is infrastructure, not an application service.

    Path handling: compose file lists are kept as PowerShell arrays and every
    path is a single array element, so a Windows drive-letter path
    (C:\Users\me\repo\deploy\compose\compose.infrastructure.yaml) or a directory
    containing spaces is passed through untouched. Nothing here splits on ':'
    except the DP_COMPOSE_EXTRA_FILES separator, which is handled explicitly and
    never applied to a drive letter.

.EXAMPLE
    ./scripts/dev/compose.ps1 up -d mysql kafka kafka-topic-init nacos

.EXAMPLE
    $env:DP_COMPOSE_EXTRA_FILES = 'deploy/compose/compose.doris-poc.yaml'
    ./scripts/dev/compose.ps1 up -d doris
#>
[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ComposeArgs
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$root    = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$envFile = Join-Path $root '.env.local'

# Path helpers live in a dot-sourceable library: this script ends by exec-ing
# docker, so it cannot be dot-sourced by a test. Keeping Split-ComposeFileList
# there lets the test exercise the real implementation.
. (Join-Path $PSScriptRoot 'lib/compose-files.ps1')

$infraComposeFile = Join-Path $root 'deploy/compose/compose.infrastructure.yaml'

# Infrastructure allow-list. Nacos is infrastructure: host services resolve it
# through NACOS_SERVER_ADDR.
$infraServices = @('mysql', 'kafka', 'kafka-topic-init', 'nacos', 'doris')

function Write-Fail { param([string]$Message) Write-Host "  [FAIL] $Message" -ForegroundColor Red }

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Fail 'docker CLI not found in PATH'
    exit 1
}
if (-not (Test-Path -LiteralPath $envFile)) {
    Write-Fail 'Local config not found: .env.local'
    Write-Host '  Create it first: ./scripts/dev/secrets-gen.ps1'
    exit 1
}

$projectName = if ($env:DP_COMPOSE_PROJECT) { $env:DP_COMPOSE_PROJECT } else { 'data-platform' }

# ---------------------------------------------------------------------------
# 1. Fixed base file set
#
# DP_COMPOSE_FILE is a compatibility shim only: it is accepted when it resolves
# to the one supported infrastructure file and rejected otherwise. Letting it
# replace the base file would allow pointing this entry point at compose.yaml.
# ---------------------------------------------------------------------------
if ($env:DP_COMPOSE_FILE) {
    $requested = Resolve-ComposePath -Candidate $env:DP_COMPOSE_FILE -Root $root
    $normalisedRequested = [System.IO.Path]::GetFullPath($requested)
    $normalisedInfra     = [System.IO.Path]::GetFullPath($infraComposeFile)
    if (-not [string]::Equals($normalisedRequested, $normalisedInfra,
            [System.StringComparison]::OrdinalIgnoreCase)) {
        Write-Fail 'DP_COMPOSE_FILE is not supported: the infrastructure entry point'
        Write-Fail '  always loads deploy/compose/compose.infrastructure.yaml.'
        Write-Fail "  Requested: $($env:DP_COMPOSE_FILE)"
        Write-Fail '  Use DP_COMPOSE_EXTRA_FILES to layer additional infrastructure files.'
        exit 2
    }
}

# A PowerShell array, not a delimited string: each path stays one argument.
$composeFiles = New-Object System.Collections.Generic.List[string]
$composeFiles.Add($infraComposeFile)

if (-not (Test-Path -LiteralPath $infraComposeFile)) {
    Write-Fail 'Compose file not found: deploy/compose/compose.infrastructure.yaml'
    exit 2
}

# ---------------------------------------------------------------------------
# 2. Opt-in extra infrastructure files
# ---------------------------------------------------------------------------
if ($env:DP_COMPOSE_EXTRA_FILES) {
    foreach ($candidate in (Split-ComposeFileList $env:DP_COMPOSE_EXTRA_FILES)) {
        $resolved = Resolve-ComposePath -Candidate $candidate -Root $root
        if (-not (Test-Path -LiteralPath $resolved)) {
            Write-Fail "Extra compose file not found: $candidate"
            exit 2
        }
        $composeFiles.Add($resolved)
    }
}

# ---------------------------------------------------------------------------
# 3. Build the argument array
#
# Splatting an array keeps each element intact, so a path with spaces or a drive
# letter is never re-split by the shell.
# ---------------------------------------------------------------------------
$argList = @('compose', '--project-name', $projectName, '--env-file', $envFile)
foreach ($f in $composeFiles) { $argList += @('-f', $f) }

# ---------------------------------------------------------------------------
# 4. Allow-list validation of the resolved service set
#
# File names are not evidence: any file can define any service. The effective
# service list is read back from Compose and every entry must be infrastructure.
# ---------------------------------------------------------------------------
$serviceOutput = & docker @argList config --services 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Fail 'Cannot resolve the Compose service set; refusing to continue.'
    Write-Fail "  Run 'config' to see the underlying Compose error."
    exit 2
}

$violations = @()
foreach ($service in @($serviceOutput)) {
    if ([string]::IsNullOrWhiteSpace($service)) { continue }
    $name = $service.Trim()
    if ($infraServices -notcontains $name) { $violations += $name }
}
if ($violations.Count -gt 0) {
    Write-Fail "Refusing to run: the compose file set defines application services: $($violations -join ' ')"
    Write-Fail "  Only infrastructure may run in containers: $($infraServices -join ' ')"
    Write-Fail '  The nine application services run on the host with JDK 21.'
    exit 2
}

if ($ComposeArgs) { $argList += $ComposeArgs }

& docker @argList
exit $LASTEXITCODE
