#Requires -Version 7.0
<#
.SYNOPSIS
  Removes the containers (the database on the host is kept) and starts the stack again.
.PARAMETER WipeCache
  Also removes the disposable pl-cache volume, so the service starts with an empty cache.
.PARAMETER AllowNonMaster
  Allow running from a branch other than master. Only for a deliberate run with a non-real PL_DATA_DIR.
.PARAMETER E2e
  Recreate the isolated end-to-end stack (stub profile, the compose project of e2e.ps1) instead of the real one: no
  branch check, no user-scope keys. Project, ports and data directory are derived by the same function as in
  e2e.ps1 (Resolve-E2eStack in common.ps1) from -Instance, so the stack recreated is exactly the one the specs run
  against; the end-to-end spec of the citation link calls this script to prove that a link still
  works after recreation with an empty cache.
.PARAMETER Instance
  With -E2e: the instance of e2e.ps1 (compose project "pl-e2e-<name>"); without it the shared project "pl-e2e".
#>
[CmdletBinding()]
param(
    [switch]$WipeCache,
    [switch]$AllowNonMaster,
    [switch]$E2e,
    [string]$Instance
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
if ($Instance -and -not $E2e) { throw '-Instance only applies together with -E2e' }
$savedEnv = @{}
foreach ($name in 'PL_E2E_HTTP_PORT', 'PL_E2E_POSTGRES_PORT', 'PL_E2E_DATA_DIR', 'PL_E2E_INSTANCE') { $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
if ($E2e) {
    # Exactly the stack e2e.ps1 would use for this instance (project, ports, data directory): one shared function.
    $stack = Resolve-E2eStack -AppDir $root -Instance $Instance
    Set-E2eEnvironment $stack
    $compose = $stack.Compose
}
else {
    Assert-RealStackAllowed $root -AllowNonMaster:$AllowNonMaster
    Import-UserScopeVariables
    $compose = @('compose')
}

Push-Location $root
try {
    if ($WipeCache) {
        docker @compose down --volumes
    }
    else {
        docker @compose down
    }
    if ($LASTEXITCODE -ne 0) { throw "docker compose down failed with exit code $LASTEXITCODE" }

    docker @compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }
    docker @compose ps
}
finally {
    Pop-Location
    foreach ($name in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($name, $savedEnv[$name], 'Process') }
}
