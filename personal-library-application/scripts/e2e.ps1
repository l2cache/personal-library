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
.PARAMETER Scenario
  "all" (default): every spec except the requirements scenario. "requirements": the requirements end-to-end check
  (e2e/requirements-e2e.spec.ts): generates the two sample books (gradlew generateSamplePdfs), phase 1 (upload, batch
  indexing, compare, citations), recreation of the stack with an empty cache (down, remove the project's pl-cache volume,
  up), phase 2 (the same links again, SHA-256 of the download). The reports are archived under
  personal-library-ui/playwright-report/<project>/requirements-phase1 and requirements-phase2 (project: pl-e2e, or pl-e2e-<instance>).
.PARAMETER Live
  With -Scenario requirements: the real vendors instead of the stub (model profile "default"; keys
  PL_ANTHROPIC_API_KEY, PL_TYPESAFE_API_KEY and PL_VOYAGE_API_KEY are loaded from the user scope, never printed). Costs
  money and takes as long as the vendor's batch; for the owner's manual acceptance run, never part of the build.
.PARAMETER TimeoutMinutes
  Longest wait for one step of the scenario that depends on a model (indexing, an answer). Default 5 (stub), 180 (-Live).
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
    [int]$PostgresPort,
    [ValidateSet('all', 'requirements')][string]$Scenario = 'all',
    [switch]$Live,
    [int]$TimeoutMinutes = 0
)

$ErrorActionPreference = 'Stop'
# The script changes PL_E2E_*, PL_BASE_URL and Path for compose and Playwright; whatever happens (including a failing
# Node check), they are restored on exit so a second run in the same session starts clean.
$savedEnv = @{}
foreach ($name in 'PL_E2E_HTTP_PORT', 'PL_E2E_POSTGRES_PORT', 'PL_E2E_DATA_DIR', 'PL_E2E_INSTANCE', 'PL_BASE_URL', 'PL_E2E_SCRIPT', 'PL_E2E_PHASE', 'PL_E2E_TIMEOUT_MINUTES', 'PL_E2E_PROFILE', 'PL_E2E_BATCH_LATENCY', 'PL_E2E_BATCH_POLL', 'PL_E2E_BATCH_MINPOLL', 'PL_E2E_BATCH_MAXPOLL', 'PL_E2E_SCENARIO', 'PL_REPORT_DIR', 'PL_SAMPLES_DIR', 'PL_E2E_STATE', 'PL_E2E_LIVE', 'PL_E2E_OUTPUT_DIR', 'Path') { $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$appDir = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'common.ps1')
$uiDir = Join-Path (Split-Path -Parent $appDir) 'personal-library-ui'
$exitCode = 1
$location = $false
if ($Live -and $Scenario -ne 'requirements') { throw '-Live applies only to -Scenario requirements' }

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
    if ($Scenario -eq 'requirements') {
        # Next to the e2e data directory: per instance (e2e-instances\<name>\samples, removed with the instance), so parallel
        # runs and worktrees never rewrite each other's books; the shared stack uses <data root>\samples.
        $samplesDir = [IO.Path]::GetFullPath((Join-Path (Split-Path -Parent $e2eDataDir) 'samples'))
        if ($Live) {
            Import-UserScopeVariables
            foreach ($name in 'PL_ANTHROPIC_API_KEY', 'PL_TYPESAFE_API_KEY', 'PL_VOYAGE_API_KEY') {
                if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) { throw "-Live needs $name (user scope or this shell)" }
            }
            # the real vendor's batch is followed at the pace of the real service, not every second
            $env:PL_E2E_PROFILE = 'default'
            $env:PL_E2E_BATCH_POLL = '5s'; $env:PL_E2E_BATCH_MINPOLL = '30s'; $env:PL_E2E_BATCH_MAXPOLL = '5m'
            if (-not $TimeoutMinutes) { $TimeoutMinutes = 180 }
        }
        else {
            $env:PL_E2E_BATCH_LATENCY = '40s'
            if (-not $TimeoutMinutes) { $TimeoutMinutes = 5 }
        }
        $env:PL_E2E_TIMEOUT_MINUTES = "$TimeoutMinutes"
        $env:PL_E2E_SCENARIO = 'requirements'
        $env:PL_E2E_LIVE = if ($Live) { '1' } else { '' }
        $env:PL_E2E_STATE = Join-Path $uiDir "e2e\.state\$($stack.Project).json"
        $env:PL_SAMPLES_DIR = $samplesDir
        Write-Host "requirements scenario ($(if ($Live) { 'LIVE vendors' } else { 'stub' })), step timeout $TimeoutMinutes min, samples $samplesDir"
        Push-Location (Join-Path (Split-Path -Parent $appDir) 'personal-library-service')
        try {
            if (Test-Path -LiteralPath $samplesDir) { Remove-Item -LiteralPath $samplesDir -Recurse -Force }
            & .\gradlew.bat generateSamplePdfs "-PsamplesDir=$samplesDir" --console=plain
            if ($LASTEXITCODE -ne 0) { throw 'generateSamplePdfs failed' }
        }
        finally { Pop-Location }
    }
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
        if ($Scenario -eq 'requirements') {
            $reports = Join-Path $uiDir "playwright-report\$project"
            $env:PL_E2E_OUTPUT_DIR = Join-Path $uiDir "test-results\$project"
            $env:PL_E2E_PHASE = '1'
            $env:PL_REPORT_DIR = Join-Path $reports 'requirements-phase1'
            npx playwright test --project=requirements
            $exitCode = $LASTEXITCODE
            if ($exitCode -eq 0) {
                # Recreation: containers removed, the data directory kept, the disposable cache volume removed.
                Write-Host "Recreating '$project' with an empty cache"
                Push-Location $appDir
                try {
                    docker @compose down
                    if ($LASTEXITCODE -ne 0) { throw 'docker compose down failed' }
                    docker volume rm "${project}_pl-cache"
                    if ($LASTEXITCODE -ne 0) { throw "removing the cache volume ${project}_pl-cache failed" }
                    docker @compose up -d --wait
                    if ($LASTEXITCODE -ne 0) { throw 'docker compose up failed' }
                }
                finally { Pop-Location }
                $env:PL_E2E_PHASE = '2'
                $env:PL_REPORT_DIR = Join-Path $reports 'requirements-phase2'
                npx playwright test --project=requirements
                $exitCode = $LASTEXITCODE
            }
        }
        else {
            npx playwright test
            $exitCode = $LASTEXITCODE
        }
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
