#Requires -Version 7.0
<#
.SYNOPSIS
  Brings up the isolated end-to-end stack (stub model profile), runs the Playwright specs and tears the stack down.
.PARAMETER NodeHome
  Directory of the Node 26 installation. Defaults to $env:PL_NODE_HOME, then D:\development\tools\node\node-v26.13.1.
.PARAMETER KeepRunning
  Leave the e2e stack running after the specs finish.
.PARAMETER Instance
  Name of a parallel e2e instance: compose project "pl-e2e-<name>", its own ports and its own data directory
  "<personal-library-data>\e2e-instances\<name>\e2e" (next to the main checkout, the same for every worktree), so
  several worktrees can run e2e at once. On a branch named "step-*" the instance defaults to the branch name; on
  "master" without -Instance the shared stack "pl-e2e" is used (ports 18080 / 55433, data directory "e2e").
  Ports: "step-NN" -> 18100 + NN*10 / 55500 + NN*10 (+5 for "step-NNb"); other names get a stable slot in
  18400.. / 55800..
.PARAMETER HttpPort
  Overrides the UI port of an instance.
.PARAMETER PostgresPort
  Overrides the PostgreSQL port of an instance.
.NOTES
  Every run starts from an empty e2e database: the e2e data directory is deleted first. The script refuses to delete
  any directory not named "e2e".
#>
[CmdletBinding()]
param(
    [string]$NodeHome = $(if ($env:PL_NODE_HOME) { $env:PL_NODE_HOME } else { 'D:\development\tools\node\node-v26.13.1' }),
    [switch]$KeepRunning,
    [string]$Instance,
    [int]$HttpPort,
    [int]$PostgresPort
)

$ErrorActionPreference = 'Stop'
# The script changes PL_E2E_*, PL_BASE_URL and Path for compose and Playwright; whatever happens (including a failing
# Node check), they are restored on exit so a second run in the same session starts clean.
$savedEnv = @{}
foreach ($name in 'PL_E2E_HTTP_PORT', 'PL_E2E_POSTGRES_PORT', 'PL_E2E_DATA_DIR', 'PL_E2E_INSTANCE', 'PL_BASE_URL', 'PL_E2E_SCRIPT', 'Path') { $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$appDir = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
$uiDir = Join-Path (Split-Path -Parent $appDir) 'personal-library-ui'
$exitCode = 1
$location = $false

try {
    $stack = Resolve-E2eStack -AppDir $appDir -Instance $Instance -HttpPort $HttpPort -PostgresPort $PostgresPort
    Set-E2eEnvironment $stack
    $project = $stack.Project
    $e2eDataDir = $stack.DataDir
    $httpPortInUse = $stack.Http
    $postgresPortInUse = $stack.Postgres
    Write-Host "e2e stack '$project': UI http://localhost:$httpPortInUse, PostgreSQL $postgresPortInUse, data $e2eDataDir"

    $env:Path = "$NodeHome;$env:Path"
    $nodeVersion = (& node -v).Trim()
    if ($nodeVersion -ne 'v26.13.1') { throw "Node v26.13.1 is required but 'node -v' printed $nodeVersion (NodeHome: $NodeHome)" }

    $compose = $stack.Compose
    Push-Location $appDir
    $location = $true

    # Stop any previous stack of this project, then make sure nothing else holds the ports: a second instance whose
    # name maps to the same slot (or any other program) would otherwise fail halfway through the start with a docker
    # error that does not say why.
    docker @compose down --volumes
    Assert-PortFree $httpPortInUse "UI of '$project'"
    Assert-PortFree $postgresPortInUse "PostgreSQL of '$project'"
    if (Test-Path -LiteralPath $e2eDataDir) { Remove-Item -LiteralPath $e2eDataDir -Recurse -Force }

    docker @compose up -d --build --wait
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }

    Push-Location $uiDir
    try {
        if (-not (Test-Path 'node_modules')) { npm ci; if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' } }
        npx playwright install chromium
        if ($LASTEXITCODE -ne 0) { throw 'playwright install failed' }
        $env:PL_BASE_URL = "http://localhost:$httpPortInUse"
        # The marker the Playwright config requires: specs that restart containers run only under this script.
        $env:PL_E2E_SCRIPT = '1'
        npx playwright test
        $exitCode = $LASTEXITCODE
    }
    finally {
        Pop-Location
    }
}
finally {
    if ($location) {
        if (-not $KeepRunning) {
            docker @compose down --volumes
        }
        Pop-Location
    }
    foreach ($name in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($name, $savedEnv[$name], 'Process') }
}
exit $exitCode
