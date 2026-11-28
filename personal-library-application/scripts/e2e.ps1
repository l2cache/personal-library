<#
.SYNOPSIS
  Brings up the isolated end-to-end stack (stub model profile), runs the Playwright specs and tears the stack down.
.PARAMETER NodeHome
  Directory of the Node 26 installation. Defaults to $env:PL_NODE_HOME, then D:\development\tools\node\node-v26.13.1.
.PARAMETER KeepRunning
  Leave the e2e stack running after the specs finish.
#>
[CmdletBinding()]
param(
    [string]$NodeHome = $(if ($env:PL_NODE_HOME) { $env:PL_NODE_HOME } else { 'D:\development\tools\node\node-v26.13.1' }),
    [switch]$KeepRunning
)

$ErrorActionPreference = 'Stop'
$appDir = Split-Path -Parent $PSScriptRoot
$uiDir = Join-Path (Split-Path -Parent $appDir) 'personal-library-ui'
$httpPort = if ($env:PL_E2E_HTTP_PORT) { $env:PL_E2E_HTTP_PORT } else { '18080' }

$env:Path = "$NodeHome;$env:Path"
$nodeVersion = (& node -v).Trim()
if ($nodeVersion -ne 'v26.13.1') { throw "Node v26.13.1 is required but 'node -v' printed $nodeVersion (NodeHome: $NodeHome)" }

$compose = @('compose', '-f', 'compose.yaml', '-f', 'compose.e2e.yaml')
$exitCode = 1
Push-Location $appDir
try {
    docker @compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }

    Push-Location $uiDir
    try {
        if (-not (Test-Path 'node_modules')) { npm ci; if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' } }
        npx playwright install chromium
        if ($LASTEXITCODE -ne 0) { throw 'playwright install failed' }
        $env:PL_BASE_URL = "http://localhost:$httpPort"
        npx playwright test
        $exitCode = $LASTEXITCODE
    }
    finally {
        Pop-Location
    }
}
finally {
    if (-not $KeepRunning) {
        docker @compose down
    }
    Pop-Location
}
exit $exitCode