<#
.SYNOPSIS
  Brings up the isolated end-to-end stack (stub model profile), runs the Playwright specs and tears the stack down.
.PARAMETER NodeHome
  Directory of the Node 26 installation. Defaults to $env:PL_NODE_HOME, then D:\development\tools\node\node-v26.13.1.
.PARAMETER KeepRunning
  Leave the e2e stack running after the specs finish.
.NOTES
  Every run starts from an empty e2e database: the e2e data directory (PL_E2E_DATA_DIR, default
  ..\..\personal-library-data\e2e) is deleted first. The script refuses to delete any directory not named "e2e".
#>
[CmdletBinding()]
param(
    [string]$NodeHome = $(if ($env:PL_NODE_HOME) { $env:PL_NODE_HOME } else { 'D:\development\tools\node\node-v26.13.1' }),
    [switch]$KeepRunning
)

$ErrorActionPreference = 'Stop'
$appDir = Split-Path -Parent $PSScriptRoot
$uiDir = Join-Path (Split-Path -Parent $appDir) 'personal-library-ui'
$e2eDataDir = if ($env:PL_E2E_DATA_DIR) { $env:PL_E2E_DATA_DIR } else { Join-Path (Split-Path -Parent $appDir) '..\personal-library-data\e2e' }
$e2eDataDir = [IO.Path]::GetFullPath($e2eDataDir, $appDir)
if ((Split-Path -Leaf $e2eDataDir) -ne 'e2e') { throw "Refusing to wipe '$e2eDataDir': the e2e data directory must be named 'e2e'" }
$env:PL_E2E_DATA_DIR = $e2eDataDir
$httpPort = if ($env:PL_E2E_HTTP_PORT) { $env:PL_E2E_HTTP_PORT } else { '18080' }

$env:Path = "$NodeHome;$env:Path"
$nodeVersion = (& node -v).Trim()
if ($nodeVersion -ne 'v26.13.1') { throw "Node v26.13.1 is required but 'node -v' printed $nodeVersion (NodeHome: $NodeHome)" }

$compose = @('compose', '-f', 'compose.yaml', '-f', 'compose.e2e.yaml')
$exitCode = 1
Push-Location $appDir
try {
    # Stop any previous e2e stack, then start from an empty database.
    docker @compose down --volumes
    if (Test-Path -LiteralPath $e2eDataDir) { Remove-Item -LiteralPath $e2eDataDir -Recurse -Force }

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
        docker @compose down --volumes
    }
    Pop-Location
}
exit $exitCode