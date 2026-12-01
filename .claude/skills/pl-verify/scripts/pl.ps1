#Requires -Version 7.0
<#
.SYNOPSIS
  Verification helper for the Personal Library repository. Runs one verification job in the foreground, writes the full
  output to a log file and prints only a compact summary (counts, failures, the build result). Never starts, stops or
  writes to the real stack.
.DESCRIPTION
  Commands (call the tool with a 600000 ms timeout; a full check takes about 3 minutes, e2e 3-5 minutes):
    check   [-Forks n]                    gradlew check --rerun-tasks (test in n forks, default 2, then largeFileTest)
    tests   -Tests p[,p2] [-Repeat n] [-Task test|largeFileTest|retrievalEvalTest] [-Forks n]
                                          really re-run the named classes: clean<Task> <task> --tests ... --no-build-cache
    ui      [-NoInstall]                  Node 26: npm ci, npm run check, npm test
    api                                   OpenAPI export, npm run api:generate, diff stat of src/api/schema.ts
    e2e     -Instance name [-Keep]        scripts\e2e.ps1 -Instance name, then removes the instance data directory
    cleanup -Instance name                removes containers, volumes, networks of pl-e2e-<name> and its data directory
    summary [-Of check|tests|ui|api|e2e]  prints the summary of the last run again (default: the most recent log)
  Logs: $env:TEMP\pl-verify\<command>.log. Read a log with offset/limit or Select-String, never whole.
.EXAMPLE
  pwsh -NoProfile -File .claude/skills/pl-verify/scripts/pl.ps1 tests -Tests '*ScopeResolverIT' -Repeat 3
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory, Position = 0)][ValidateSet('check', 'tests', 'ui', 'api', 'e2e', 'cleanup', 'summary')][string]$Command,
    [string[]]$Tests,
    [ValidateRange(1, 10)][int]$Repeat = 1,
    [ValidateSet('test', 'largeFileTest', 'retrievalEvalTest')][string]$Task = 'test',
    [ValidateRange(1, 8)][int]$Forks = 0,
    [string]$Instance,
    [switch]$Keep,
    [switch]$NoInstall,
    [ValidateSet('check', 'tests', 'ui', 'api', 'e2e')][string]$Of
)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\..'))
$service = Join-Path $repo 'personal-library-service'
$ui = Join-Path $repo 'personal-library-ui'
$app = Join-Path $repo 'personal-library-application'
$dataRoot = Join-Path (Split-Path -Parent $repo) 'personal-library-data'
$nodeHome = if ($env:PL_NODE_HOME) { $env:PL_NODE_HOME } else { 'D:\development\tools\node\node-v26.13.1' }
$logDir = Join-Path ([IO.Path]::GetTempPath()) 'pl-verify'
New-Item -ItemType Directory -Force $logDir | Out-Null

function Get-Log([string]$name) { Join-Path $logDir "$name.log" }

function Assert-Instance {
    if ($Instance -notmatch '^[a-z0-9][a-z0-9_-]{0,30}$') { throw '-Instance <name> is required: lower-case letters, digits, "-" and "_" (developer s<NN>, reviewer r<NN>).' }
}

function Use-Node {
    if (-not ($env:Path -split ';' | Where-Object { $_ -eq $nodeHome })) { $env:Path = "$nodeHome;$env:Path" }
    $v = (& node -v).Trim()
    if ($v -ne 'v26.13.1') { throw "Node v26.13.1 is required, 'node -v' printed $v (PL_NODE_HOME / $nodeHome)" }
}

function Invoke-Logged([string]$log, [scriptblock]$body) {
    # Runs $body with all output appended to $log; returns the exit code of the last native command.
    $global:LASTEXITCODE = 0
    & $body *>> $log
    return $global:LASTEXITCODE
}

# -Dirs: the result directories of the Gradle task(s) that were run; another task's files, even fresh ones, are not summed
function Write-GradleSummary([string]$log, [datetime]$since, [int]$code, [string[]]$Dirs = @()) {
    $resultRoot = Join-Path $service 'build\test-results'
    $total = 0; $fail = 0; $err = 0; $skip = 0; $bad = @(); $perTask = @()
    foreach ($d in Get-ChildItem $resultRoot -Directory -ErrorAction SilentlyContinue | Where-Object { -not $Dirs -or $_.Name -in $Dirs }) {
        $t = 0; $f = 0
        foreach ($x in Get-ChildItem $d.FullName -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $since }) {
            $r = ([xml](Get-Content -LiteralPath $x.FullName -Raw)).testsuite
            $t += [int]$r.tests; $f += [int]$r.failures + [int]$r.errors
            $total += [int]$r.tests; $fail += [int]$r.failures; $err += [int]$r.errors; $skip += [int]$r.skipped
            foreach ($c in $r.testcase) {
                $p = if ($c.failure) { $c.failure } elseif ($c.error) { $c.error } else { $null }
                if ($p) {
                    $m = ("$($p.message)" -replace '\s+', ' ').Trim()
                    $bad += "  $($c.classname.Split('.')[-1]) > $($c.name): $($m.Substring(0, [Math]::Min(200, $m.Length)))"
                }
            }
        }
        if ($t -gt 0) { $perTask += "$($d.Name) $t tests, $f failed" }
    }
    "tests run in this job: $total, failures $fail, errors $err, skipped $skip" + $(if ($perTask) { " ($($perTask -join '; '))" } else { '' })
    if ($bad) { 'failed tests:'; $bad | Select-Object -First 25; if ($bad.Count -gt 25) { "  ... $($bad.Count - 25) more (see the log)" } }
    if ($code -ne 0) {
        'build output around the failure:'
        Select-String -LiteralPath $log -Pattern '^(FAILURE:|\* What went wrong|> (?!Task |Run with --)|e: |.*\.(java|kts):\d+: error|.*error:)' |
            Select-Object -First 30 | ForEach-Object { "  $($_.Line.Trim())" }
    }
    Select-String -LiteralPath $log -Pattern '^BUILD (SUCCESSFUL|FAILED) in ' | Select-Object -Last 1 | ForEach-Object { $_.Line }
}

function Write-NodeSummary([string]$log, [int]$code = 0) {
    Select-String -LiteralPath $log -Pattern '(Test Files|^\s+Tests\s+\d|\d+ passed|\d+ failed|\d+ flaky|\d+ skipped|error TS\d+|\d+ problems?|^\s+✘|^\s+x\s|FAIL\s|npm (ERR|error)|Error: |exit code)' |
        Select-Object -Last 40 | ForEach-Object { "  $($_.Line.Trim())" }
    if ($code -ne 0) {
        'last lines of the log:'
        Get-Content -LiteralPath $log -Tail 60 | Where-Object { $_.Trim() } | Select-Object -Last 10 | ForEach-Object { "  $($_.Trim())" }
    }
}

function Invoke-OpenApiExport([string]$log) {
    Push-Location $service
    try { return Invoke-Logged $log { .\gradlew.bat cleanTest test --tests '*OpenApiSpecExportTest' --no-build-cache --console=plain } } finally { Pop-Location }
}

function Write-Result([string]$name, [int]$code, [datetime]$start) {
    $log = Get-Log $name
    "RESULT $name exit=$code duration=$([int]((Get-Date) - $start).TotalSeconds)s log=$log"
}

function Invoke-Cleanup {
    Assert-Instance
    $project = "pl-e2e-$Instance"
    $label = "label=com.docker.compose.project=$project"
    $c = @(docker ps -aq --filter $label); if ($c.Count) { docker rm -f @c | Out-Null }
    $v = @(docker volume ls -q --filter $label); if ($v.Count) { docker volume rm @v | Out-Null }
    $n = @(docker network ls -q --filter $label); if ($n.Count) { docker network rm @n | Out-Null }
    $dir = Join-Path $dataRoot "e2e-instances\$Instance"
    if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
    $parent = Join-Path $dataRoot 'e2e-instances'
    "cleanup ${project}: removed $($c.Count) containers, $($v.Count) volumes, $($n.Count) networks; data directory gone: $(-not (Test-Path -LiteralPath $dir)); other instance directories: $(@(Get-ChildItem -LiteralPath $parent -Directory -ErrorAction SilentlyContinue).Name -join ', ')"
}

$start = Get-Date
switch ($Command) {
    'check' {
        $log = Get-Log 'check'; Set-Content -LiteralPath $log -Value "check started $start"
        $a = @('check', '--rerun-tasks', '--console=plain'); if ($Forks) { $a += "-PtestForks=$Forks" }
        Push-Location $service
        try { $code = Invoke-Logged $log { .\gradlew.bat @a } } finally { Pop-Location }
        Write-Result 'check' $code $start
        Write-GradleSummary $log $start $code @('test', 'largeFileTest')
        exit $code
    }
    'tests' {
        if (-not $Tests) { throw '-Tests <pattern> is required, e.g. -Tests "*ScopeResolverIT" (several: -Tests "*AIT","*BIT")' }
        $log = Get-Log 'tests'; Set-Content -LiteralPath $log -Value "tests started $start"
        $clean = 'clean' + $Task.Substring(0, 1).ToUpper() + $Task.Substring(1)
        $a = @($clean, $Task) + @($Tests | ForEach-Object { '--tests', $_ }) + @('--no-build-cache', '--console=plain')
        if ($Forks) { $a += "-PtestForks=$Forks" }
        $worst = 0
        for ($i = 1; $i -le $Repeat; $i++) {
            $runStart = Get-Date
            Add-Content -LiteralPath $log -Value "=== run $i of $Repeat ==="
            Push-Location $service
            try { $code = Invoke-Logged $log { .\gradlew.bat @a } } finally { Pop-Location }
            if ($code -ne 0) { $worst = $code }
            "--- run $i of ${Repeat}: exit=$code"
            Write-GradleSummary $log $runStart $code @($Task)
        }
        Write-Result 'tests' $worst $start
        exit $worst
    }
    'ui' {
        $log = Get-Log 'ui'; Set-Content -LiteralPath $log -Value "ui started $start"
        Use-Node
        $code = 0
        # npm run check (api:check) compares src/api/schema.ts with build/openapi.json, which a clean test run removes.
        if (-not (Test-Path -LiteralPath (Join-Path $service 'build\openapi.json'))) {
            'build/openapi.json is missing: exporting it first'
            $code = Invoke-OpenApiExport $log
        }
        Push-Location $ui
        try {
            if ($code -eq 0 -and -not $NoInstall) { $code = Invoke-Logged $log { npm ci } }
            if ($code -eq 0) { $code = Invoke-Logged $log { npm run check } }
            if ($code -eq 0) { $code = Invoke-Logged $log { npm test } }
        }
        finally { Pop-Location }
        Write-Result 'ui' $code $start
        Write-NodeSummary $log $code
        exit $code
    }
    'api' {
        $log = Get-Log 'api'; Set-Content -LiteralPath $log -Value "api started $start"
        $code = Invoke-OpenApiExport $log
        if ($code -ne 0) { Write-Result 'api' $code $start; Write-GradleSummary $log $start $code @('test'); exit $code }
        Use-Node
        Push-Location $ui
        try { $code = Invoke-Logged $log { npm run api:generate } } finally { Pop-Location }
        Write-Result 'api' $code $start
        Write-NodeSummary $log $code
        $schema = 'personal-library-ui/src/api/schema.ts'
        git -C $repo diff --quiet -- $schema 2>$null
        if ($LASTEXITCODE -eq 0) {
            # The generator writes LF; with core.autocrlf=true git can list the file as modified without a content change.
            if (git -C $repo status --porcelain -- $schema 2>$null) { git -C $repo checkout -- $schema 2>$null }
            'schema.ts: no change'
        }
        else {
            'schema.ts changed (commit it):'
            git -C $repo diff --stat -- $schema 2>$null
        }
        exit $code
    }
    'e2e' {
        Assert-Instance
        $log = Get-Log 'e2e'; Set-Content -LiteralPath $log -Value "e2e $Instance started $start"
        $code = Invoke-Logged $log { pwsh -NoProfile -File (Join-Path $app 'scripts\e2e.ps1') -Instance $Instance -NodeHome $nodeHome }
        Write-Result 'e2e' $code $start
        Write-NodeSummary $log $code
        if (-not $Keep) { Invoke-Cleanup }
        exit $code
    }
    'cleanup' { Invoke-Cleanup }
    'summary' {
        $name = if ($Of) { $Of } else { (Get-ChildItem $logDir -Filter '*.log' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).BaseName }
        if (-not $name) { throw 'No log yet.' }
        $log = Get-Log $name
        "summary of the last '$name' run (log $log, written $((Get-Item $log).LastWriteTime))"
        if ($name -in 'check', 'tests', 'api') {
            $since = [datetime]::MinValue
            if ((Get-Content -LiteralPath $log -TotalCount 1) -match 'started (.+)$') { $since = [datetime]$Matches[1] }
            Write-GradleSummary $log $since $(if (Select-String -LiteralPath $log -Pattern '^BUILD FAILED' -Quiet) { 1 } else { 0 })
        }
        else { Write-NodeSummary $log }
    }
}
