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
foreach ($name in 'PL_E2E_HTTP_PORT', 'PL_E2E_POSTGRES_PORT', 'PL_E2E_DATA_DIR', 'PL_E2E_INSTANCE', 'PL_BASE_URL', 'Path') { $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$appDir = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
$uiDir = Join-Path (Split-Path -Parent $appDir) 'personal-library-ui'
$exitCode = 1
$location = $false

try {
    $branch = Get-GitBranch $appDir
    if (-not $Instance -and $branch -like 'step-*') { $Instance = $branch }

    if ($Instance) {
        if ($Instance -notmatch '^[a-z0-9][a-z0-9_-]{0,30}$') {
            throw "Invalid instance name '$Instance': use lower-case letters, digits, '-' and '_' (at most 31 characters)"
        }
        $ports = Get-InstancePorts $Instance
        if ($HttpPort) { $ports.Http = $HttpPort }
        if ($PostgresPort) { $ports.Postgres = $PostgresPort }
        $e2eDataDir = Join-Path (Get-DataRoot $appDir) "e2e-instances\$Instance\e2e"
        $project = "pl-e2e-$Instance"
        $env:PL_E2E_INSTANCE = $Instance
        $env:PL_E2E_HTTP_PORT = "$($ports.Http)"
        $env:PL_E2E_POSTGRES_PORT = "$($ports.Postgres)"
    }
    else {
        $project = 'pl-e2e'
        $env:PL_E2E_INSTANCE = ''
        $e2eDataDir = if ($savedEnv['PL_E2E_DATA_DIR']) { $savedEnv['PL_E2E_DATA_DIR'] } else { Join-Path (Split-Path -Parent $appDir) '..\personal-library-data\e2e' }
        if ($HttpPort) { $env:PL_E2E_HTTP_PORT = "$HttpPort" }
        if ($PostgresPort) { $env:PL_E2E_POSTGRES_PORT = "$PostgresPort" }
    }
    $e2eDataDir = [IO.Path]::GetFullPath($e2eDataDir, $appDir)
    if ((Split-Path -Leaf $e2eDataDir) -ne 'e2e') { throw "Refusing to wipe '$e2eDataDir': the e2e data directory must be named 'e2e'" }
    $env:PL_E2E_DATA_DIR = $e2eDataDir
    $httpPortInUse = if ($env:PL_E2E_HTTP_PORT) { $env:PL_E2E_HTTP_PORT } else { '18080' }
    $postgresPortInUse = if ($env:PL_E2E_POSTGRES_PORT) { $env:PL_E2E_POSTGRES_PORT } else { '55433' }
    Write-Host "e2e stack '$project': UI http://localhost:$httpPortInUse, PostgreSQL $postgresPortInUse, data $e2eDataDir"

    $env:Path = "$NodeHome;$env:Path"
    $nodeVersion = (& node -v).Trim()
    if ($nodeVersion -ne 'v26.13.1') { throw "Node v26.13.1 is required but 'node -v' printed $nodeVersion (NodeHome: $NodeHome)" }

    $compose = @('compose', '-p', $project, '-f', 'compose.yaml', '-f', 'compose.e2e.yaml')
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
