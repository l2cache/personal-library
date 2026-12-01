#Requires -Version 7.0
# Stop hook in the frontmatter of step-developer and step-reviewer (Claude Code runs it as SubagentStop; see README.md
# here). Keeps the agent working once when it is about to hand back with its own work unfinished. It judges only what
# this agent did, read from its own transcript (agent_transcript_path, else <session>\subagents\agent-<agent_id>.jsonl next to
# transcript_path, else the records of its agent_id in transcript_path):
# - background shell commands it started (run_in_background) that have no completion notice and were not stopped
#   with TaskStop; Monitor watchers are never counted;
# - uncommitted changes to files it wrote with Write/Edit/NotebookEdit or named in its shell commands, in the git
#   repositories those files belong to (its worktree, not master of another agent). Without a readable transcript:
#   the whole `git status` of its cwd repository;
# - e2e instances it started (e2e.ps1 / recreate.ps1 / "pl.ps1 e2e" / "docker compose -p pl-e2e-<name>" with that
#   name) that still have pl-e2e-<name>-* containers or a personal-library-data\e2e-instances\<name> folder.
# It fires at most once per agent_id: a marker in %TEMP%\pl-exit-check survives repeated stops, and stop_hook_active
# is honoured too, so a deliberate "incomplete, stopped" hand-back always goes through the second time.
# Test seams: PL_EXIT_CHECK_DOCKER_NAMES (comma-separated container names instead of "docker ps -a") and
# PL_EXIT_CHECK_STATE_DIR (marker directory).
# Fail safe: any problem in this script lets the agent stop.
param([ValidateSet('developer', 'reviewer')][string]$Role = 'reviewer')

function Get-Norm([string]$p) {
    try { [IO.Path]::GetFullPath($p).TrimEnd('\', '/').Replace('/', '\').ToLowerInvariant() } catch { $null }
}
$script:topCache = @{}
function Get-RepoTop([string]$dir) {
    if (-not $dir) { return $null }
    $key = Get-Norm $dir
    if ($script:topCache.ContainsKey($key)) { return $script:topCache[$key] }
    $top = $null
    if (Test-Path -LiteralPath $dir -PathType Container) {
        $t = git -C $dir rev-parse --show-toplevel 2>$null
        if ($LASTEXITCODE -eq 0 -and $t) { $top = Get-Norm $t }
    }
    $script:topCache[$key] = $top
    $top
}
# Dirty paths of one repository, as normalised absolute paths.
function Get-Dirty([string]$top) {
    $raw = (git -C $top status --porcelain=v1 -z --untracked-files=all 2>$null) -join "`0"
    if ($LASTEXITCODE -ne 0) { return $null }
    $parts = $raw -split "`0"
    $out = [Collections.Generic.List[string]]::new()
    for ($i = 0; $i -lt $parts.Count; $i++) {
        $e = $parts[$i]
        if ($e.Length -lt 4) { continue }
        $out.Add((Get-Norm (Join-Path $top $e.Substring(3))))
        if ($e[0] -in 'R', 'C') { $i++ }
    }
    , $out
}

try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if (-not $in.hook_event_name -or $in.stop_hook_active -eq $true) { exit 0 }

    # Once per agent.
    $stateDir = if ($env:PL_EXIT_CHECK_STATE_DIR) { $env:PL_EXIT_CHECK_STATE_DIR } else { Join-Path ([IO.Path]::GetTempPath()) 'pl-exit-check' }
    $agentKey = (([string]$in.agent_id) -replace '[^A-Za-z0-9_-]', '')
    if (-not $agentKey) { $agentKey = 'session-' + (([string]$in.session_id) -replace '[^A-Za-z0-9_-]', '') }
    $marker = Join-Path $stateDir "$agentKey.fired"
    if (Test-Path -LiteralPath $marker) { exit 0 }

    $root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..')).TrimEnd('\', '/')

    # Read the agent's own transcript.
    # The subagent's own file: agent_transcript_path, else <session>\subagents\agent-<agent_id>.jsonl next to
    # transcript_path, else transcript_path itself (then only records carrying this agentId count).
    $tpath = [string]$in.agent_transcript_path; $fromAgentFile = [bool]$tpath
    if (-not $tpath -and $in.transcript_path -and $in.agent_id) {
        $cand = Join-Path ([string]$in.transcript_path -replace '\.jsonl$', '') "subagents\agent-$agentKey.jsonl"
        if (Test-Path -LiteralPath $cand -PathType Leaf) { $tpath = $cand; $fromAgentFile = $true }
    }
    if (-not $tpath) { $tpath = [string]$in.transcript_path }
    $readable = $tpath -and (Test-Path -LiteralPath $tpath -PathType Leaf)
    $records = 0
    $shellCmds = [Collections.Generic.List[string]]::new()
    $touched = [Collections.Generic.HashSet[string]]::new()
    $cwds = [Collections.Generic.List[string]]::new()
    $bgStarted = [ordered]@{}            # task id -> description (shell commands run in the background)
    $monitorIds = [Collections.Generic.HashSet[string]]::new()
    $ended = [Collections.Generic.HashSet[string]]::new()
    $bgToolUse = @{}                     # tool_use id -> command, for run_in_background calls
    if ($readable) {
        foreach ($line in [IO.File]::ReadLines($tpath)) {
            if (-not $line) { continue }
            $r = try { $line | ConvertFrom-Json -Depth 50 } catch { $null }
            if (-not $r) { continue }
            if ($in.agent_id -and $r.agentId -and $r.agentId -ne $in.agent_id) { continue }
            if (-not $r.agentId -and -not $fromAgentFile -and $in.agent_id) { continue }
            $records++
            if ($r.cwd) { $cwds.Add([string]$r.cwd) }
            $content = @()
            if ($r.message -and $r.message.content -is [array]) { $content = $r.message.content }
            foreach ($c in $content) {
                if ($c.type -eq 'tool_use') {
                    $ti = $c.input
                    switch ($c.name) {
                        { $_ -in 'Bash', 'PowerShell' } {
                            if ($ti.command) { $shellCmds.Add([string]$ti.command) }
                            if ($ti.run_in_background -eq $true) { $bgToolUse[[string]$c.id] = [string]$ti.command }
                        }
                        { $_ -in 'Write', 'Edit', 'MultiEdit', 'NotebookEdit' } {
                            $fp = if ($ti.file_path) { $ti.file_path } else { $ti.notebook_path }
                            if ($fp) { $n = Get-Norm $fp; if ($n) { [void]$touched.Add($n) } }
                        }
                        'TaskStop' { if ($ti.task_id) { [void]$ended.Add([string]$ti.task_id) }; if ($ti.shell_id) { [void]$ended.Add([string]$ti.shell_id) } }
                        'KillShell' { if ($ti.shell_id) { [void]$ended.Add([string]$ti.shell_id) } }
                    }
                }
                elseif ($c.type -eq 'tool_result') {
                    $txt = if ($c.content -is [string]) { $c.content } else { (@($c.content | ForEach-Object { $_.text }) -join "`n") }
                    $m = [regex]::Match([string]$txt, 'running in background with ID:\s*([A-Za-z0-9_-]+)')
                    if ($m.Success -and $bgToolUse.ContainsKey([string]$c.tool_use_id)) { $bgStarted[$m.Groups[1].Value] = $bgToolUse[[string]$c.tool_use_id] }
                    $m = [regex]::Match([string]$txt, 'Monitor started \(task\s+([A-Za-z0-9_-]+)')
                    if ($m.Success) { [void]$monitorIds.Add($m.Groups[1].Value) }
                }
            }
            # Completion notices (queued commands, user or system messages): <task-id>X</task-id> ... <status>Y</status>.
            foreach ($m in [regex]::Matches($line, '<task-id>([^<]+)</task-id>.*?<status>([^<]+)</status>')) {
                if ($m.Groups[2].Value.Trim() -notmatch '^(running|pending|started)$') { [void]$ended.Add($m.Groups[1].Value.Trim()) }
            }
        }
    }
    $haveTranscript = $readable -and $records -gt 0

    $problems = @()

    # 1. Background tasks of this agent that are still running.
    if ($haveTranscript) {
        $running = @($bgStarted.Keys | Where-Object { -not $ended.Contains($_) -and -not $monitorIds.Contains($_) })
        # A status in the hook input, when there is one, wins over the transcript.
        foreach ($t in @($in.background_tasks | Where-Object { $_ })) {
            $id = [string]$(if ($t.id) { $t.id } elseif ($t.task_id) { $t.task_id } else { '' })
            if ($id -and $t.status -and [string]$t.status -notmatch '^(running|pending)$') { $running = @($running | Where-Object { $_ -ne $id }) }
        }
        if ($running.Count -gt 0) {
            $problems += "$($running.Count) background command(s) you started are still running ($($running -join ', ')). Wait for them (or stop them with TaskStop) before you hand back; a hand-back cannot report results that are not in yet."
        }
    }

    # 2. Uncommitted changes to this agent's own files, in the repositories it worked in.
    $tops = [ordered]@{}
    if ($haveTranscript) {
        foreach ($f in $touched) { $t = Get-RepoTop (Split-Path -Parent $f); if ($t) { $tops[$t] = $true } }
        $lastCwd = if ($cwds.Count) { $cwds[$cwds.Count - 1] } else { [string]$in.cwd }
        $t = Get-RepoTop $lastCwd; if ($t) { $tops[$t] = $true }
    }
    else {
        $t = Get-RepoTop $(if ($in.cwd) { [string]$in.cwd } else { $root }); if ($t) { $tops[$t] = $true }
    }
    $cmdText = ($shellCmds -join "`n").Replace('/', '\').ToLowerInvariant()
    $mine = [Collections.Generic.List[string]]::new()
    foreach ($top in $tops.Keys) {
        $dirty = Get-Dirty $top
        if ($null -eq $dirty) { continue }
        foreach ($d in $dirty) {
            if (-not $haveTranscript) { $mine.Add($d); continue }
            $rel = $d.Substring([Math]::Min($d.Length, $top.Length)).TrimStart('\')
            # The developer also owns files it named in its shell commands (git mv, Remove-Item, generators run on a path).
            if ($touched.Contains($d) -or ($Role -eq 'developer' -and $rel -and $cmdText.Contains($rel))) { $mine.Add($d) }
        }
    }
    if ($mine.Count -gt 0) {
        $what = if ($Role -eq 'developer') { 'Commit your work (explicit paths, the subject the lead gave you) or remove what does not belong.' } else { 'You are read-only: undo these changes.' }
        $problems += "uncommitted changes to files you touched ($($mine.Count), first: $($mine[0])). $what"
    }

    # 3. e2e instances this agent started that are still there.
    $instances = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($c in $shellCmds) {
        foreach ($seg in ($c -split '(?:\r?\n|;|&&|\|\|)')) {
            if ($seg -match '(e2e\.ps1|recreate\.ps1|pl\.ps1[''"]?\s+e2e)\b' -and $seg -match '\s-Instance(?:\s+|:)[''"]?([A-Za-z0-9][A-Za-z0-9_-]*)') { [void]$instances.Add($Matches[1]) }
            if ($seg -match 'docker(\.exe)?\s+compose\b.*\s(?:-p|--project-name)[\s=]+[''"]?pl-e2e-([A-Za-z0-9][A-Za-z0-9_-]*)' -and $seg -match '\s(up|run|create|start)\b') { [void]$instances.Add($Matches[2]) }
        }
    }
    if ($instances.Count -gt 0) {
        $names = if ($null -ne $env:PL_EXIT_CHECK_DOCKER_NAMES) { @($env:PL_EXIT_CHECK_DOCKER_NAMES -split ',' | Where-Object { $_ }) }
        else { $n = @(docker ps -a --filter 'name=pl-e2e-' --format '{{.Names}}' 2>$null | Where-Object { $_ }); if ($LASTEXITCODE -eq 0) { $n } else { @() } }
        $data = Join-Path (Split-Path -Parent $root) 'personal-library-data\e2e-instances'
        foreach ($i in $instances) {
            $left = @()
            $cs = @($names | Where-Object { $_ -like "pl-e2e-$i-*" -or $_ -like "pl-e2e-${i}_*" })
            if ($cs.Count) { $left += "containers $($cs -join ', ')" }
            if (Test-Path -LiteralPath (Join-Path $data $i)) { $left += "folder $(Join-Path $data $i)" }
            if ($left.Count) { $problems += "your e2e instance '$i' is still there ($($left -join '; ')). Tear it down: pl.ps1 cleanup -Instance $i." }
        }
    }

    if ($problems.Count -gt 0) {
        New-Item -ItemType Directory -Force -Path $stateDir | Out-Null
        Set-Content -LiteralPath $marker -Value (Get-Date -Format o)
        Get-ChildItem -LiteralPath $stateDir -Filter '*.fired' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-14) } | Remove-Item -Force -ErrorAction SilentlyContinue
        [Console]::Error.WriteLine("Exit check before hand-back:`n- " + ($problems -join "`n- ") + "`nFix what is yours, then finish. If you are stopping deliberately (work incomplete, a permission denial, a question for the lead), say so in your report and finish again: this check fires only once per agent.")
        exit 2
    }
}
catch { }
exit 0
