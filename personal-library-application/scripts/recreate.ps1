#Requires -Version 7.0
<#
.SYNOPSIS
  Removes the containers (the database on the host is kept) and starts the stack again.
.PARAMETER WipeCache
  Also removes the disposable pl-cache volume, so the service starts with an empty cache.
.PARAMETER AllowNonMaster
  Allow running from a branch other than master. Only for a deliberate run with a non-real PL_DATA_DIR.
#>
[CmdletBinding()]
param(
    [switch]$WipeCache,
    [switch]$AllowNonMaster
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
Assert-RealStackAllowed $root -AllowNonMaster:$AllowNonMaster
Import-UserScopeVariables

Push-Location $root
try {
    if ($WipeCache) {
        docker compose down --volumes
    }
    else {
        docker compose down
    }
    if ($LASTEXITCODE -ne 0) { throw "docker compose down failed with exit code $LASTEXITCODE" }

    docker compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }
    docker compose ps
}
finally {
    Pop-Location
}