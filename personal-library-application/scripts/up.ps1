#Requires -Version 7.0
<#
.SYNOPSIS
  Builds and starts the Personal Library stack and waits until every service is healthy.
.PARAMETER AllowNonMaster
  Allow running from a branch other than master. Only for a deliberate run with a non-real PL_DATA_DIR: the real
  stack (project "personal-library") and the owner's database belong to master.
#>
[CmdletBinding()]
param(
    [switch]$AllowNonMaster
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
Assert-RealStackAllowed $root -AllowNonMaster:$AllowNonMaster
Import-UserScopeVariables

Push-Location $root
try {
    docker compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }
    docker compose ps
    $port = if ($env:PL_HTTP_PORT) { $env:PL_HTTP_PORT } else { '8080' }
    Write-Host "Personal Library is running at http://localhost:$port"
}
finally {
    Pop-Location
}