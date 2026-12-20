<#
.SYNOPSIS
    Compose file-path helpers shared by compose.ps1 and its tests.

.DESCRIPTION
    Dot-source this file; it defines functions only and has no side effects.

    Why this is a separate file: compose.ps1 ends by exec-ing docker, so it
    cannot be dot-sourced from a test. Keeping the path logic here lets the test
    exercise the *real* implementation instead of a copy or a re-parsed
    substring, which is what made the previous version fragile.

    The functions exist because Windows drive letters collide with the ':'
    separator that Compose uses for file lists (COMPOSE_FILE). Splitting
    "C:\repo\a.yaml:D:\repo\b.yaml" on ':' naively yields "C", "\repo\a.yaml",
    "D", "\repo\b.yaml" - four bogus entries. The split below is drive-letter
    aware and never touches the rest of the path, so spaces survive too.
#>

<#
  Resolve a compose file reference to an absolute path.

  A Windows drive-letter path (C:\... or C:/...) is already rooted and is
  returned as-is. Only genuinely relative references are joined to $Root.

  The drive letter is matched explicitly rather than relying on
  [System.IO.Path]::IsPathRooted: on non-Windows hosts that API does not treat
  "C:\x" as rooted, so the same config value would resolve differently depending
  on where the script runs. The explicit check keeps the behaviour identical and
  makes it testable on any platform.

  This function never splits its input: the caller decides where separators are.
#>
function Resolve-ComposePath {
    param(
        [Parameter(Mandatory = $true)][string]$Candidate,
        [Parameter(Mandatory = $true)][string]$Root
    )
    if ([string]::IsNullOrWhiteSpace($Candidate)) { return $Candidate }
    # Windows drive-absolute: one letter, colon, then \ or /.
    if ($Candidate -match '^[A-Za-z]:[\\/]') { return $Candidate }
    if ([System.IO.Path]::IsPathRooted($Candidate)) { return $Candidate }
    return (Join-Path $Root $Candidate)
}

<#
  Split a DP_COMPOSE_EXTRA_FILES value into file references.

  The separator is ':' to match Compose's own COMPOSE_FILE convention, but a
  drive letter also uses ':'. A colon is treated as part of the path (not a
  separator) when all of the following hold:

    - it is the second character of the current segment,
    - the first character is a letter (the drive letter),
    - the next character is '\' or '/'.

  Every resulting entry stays a single string, so a path containing spaces is
  passed to docker as one argument.
#>
function Split-ComposeFileList {
    param([string]$Value)

    $result = New-Object System.Collections.Generic.List[string]
    if ([string]::IsNullOrWhiteSpace($Value)) { return @() }

    $current = New-Object System.Text.StringBuilder
    for ($i = 0; $i -lt $Value.Length; $i++) {
        $ch = $Value[$i]
        if ($ch -ne ':') {
            [void]$current.Append($ch)
            continue
        }

        $isDriveColon = ($current.Length -eq 1 -and
                         [char]::IsLetter($current[0]) -and
                         $i + 1 -lt $Value.Length -and
                         ($Value[$i + 1] -eq '\' -or $Value[$i + 1] -eq '/'))
        if ($isDriveColon) {
            [void]$current.Append($ch)
            continue
        }

        $result.Add($current.ToString())
        [void]$current.Clear()
    }
    $result.Add($current.ToString())

    return @($result | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
}
