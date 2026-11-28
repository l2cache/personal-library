<#
.SYNOPSIS
  Removes the containers (the database on the host is kept) and starts the stack again.
.PARAMETER WipeCache
  Also removes the disposable pl-cache volume, so the service starts with an empty cache.
#>
[CmdletBinding()]
param(
    [switch]$WipeCache
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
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