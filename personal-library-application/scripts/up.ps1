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
    # Same precedence as docker compose: the process environment, then .env, then the default.
    $bind = $env:PL_HTTP_BIND
    $envFile = Join-Path $root '.env'
    if (-not $bind -and (Test-Path $envFile)) {
        $line = Get-Content $envFile | Where-Object { $_ -match '^\s*PL_HTTP_BIND\s*=' } | Select-Object -Last 1
        if ($line) { $bind = ($line -split '=', 2)[1].Trim().Trim('"') }
    }
    if (-not $bind) { $bind = '127.0.0.1' }
    if ($bind -ne '127.0.0.1' -and $bind -ne 'localhost') {
        $addresses = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
            Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' -and $_.InterfaceAlias -notmatch 'vEthernet|WSL|Loopback' }
        foreach ($a in $addresses) { Write-Host "  on the local network: http://$($a.IPAddress):$port (no authentication)" }
    }
}
finally {
    Pop-Location
}