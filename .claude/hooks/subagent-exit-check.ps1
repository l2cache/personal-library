#Requires -Version 7.0
# TRIAL (see .claude/TRIAL.md). Stop hook in the frontmatter of step-developer and step-reviewer (Claude Code runs it as
# SubagentStop). Keeps the agent working once when it is about to hand back with background tasks still running,
# uncommitted changes, an e2e stack or an e2e data directory left behind, or (developer) a last commit whose subject does
# not start with "Step NN: ". It blocks once only: when stop_hook_active is true (the agent is already continuing because
# of this hook) it lets the agent stop, so a deliberate "incomplete, stopped" hand-back still goes through.
# The repository root is derived from this script's location (<repo>/.claude/hooks).
# Fail safe: any problem in this script lets the agent stop.
param([ValidateSet('developer', 'reviewer')][string]$Role = 'reviewer')
try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if (-not $in.hook_event_name -or $in.stop_hook_active -eq $true) { exit 0 }
    $root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..')).TrimEnd('\', '/')
    $problems = @()
    $bg = @($in.background_tasks | Where-Object { $_ })
    if ($bg.Count -gt 0) {
        $problems += "$($bg.Count) background task(s) are still running. Wait for them in the foreground (or stop them) before you hand back; a hand-back cannot report results that are not in yet."
    }
    $status = @(git -C $root status --porcelain 2>$null)
    $gitOk = ($LASTEXITCODE -eq 0)
    if ($gitOk -and $status.Count -gt 0) {
        $what = if ($Role -eq 'developer') { 'Commit your work (explicit paths, subject "Step NN: ...") or remove what does not belong.' } else { 'You are read-only: undo only changes you made yourself and report the rest (they may be the developer''s).' }
        $problems += "git status is not clean ($($status.Count) entries, first: $($status[0].Trim())). $what"
    }
    if ($Role -eq 'developer' -and $gitOk) {
        $subject = git -C $root log -1 --format=%s 2>$null
        if ($subject -and $subject -notmatch '^Step \d+[a-z]?: ') { $problems += "the last commit subject '$subject' does not start with 'Step NN: '." }
    }
    $names = @(docker ps -a --filter 'name=pl-e2e-' --format '{{.Names}}' 2>$null | Where-Object { $_ })
    if ($LASTEXITCODE -eq 0 -and $names.Count -gt 0) {
        $problems += "e2e containers still exist: $($names -join ', '). Tear down the instance you started (pl.ps1 cleanup -Instance <name>); leave stacks you did not start alone and mention them."
    }
    $inst = Join-Path (Split-Path -Parent $root) 'personal-library-data\e2e-instances'
    if (Test-Path -LiteralPath $inst) {
        $dirs = @(Get-ChildItem -LiteralPath $inst -Directory -ErrorAction SilentlyContinue)
        if ($dirs.Count -gt 0) { $problems += "e2e data directories remain in $inst : $($dirs.Name -join ', '). Delete the one you created (pl.ps1 cleanup -Instance <name>)." }
    }
    if ($problems.Count -gt 0) {
        [Console]::Error.WriteLine("Exit check before hand-back:`n- " + ($problems -join "`n- ") + "`nFix what is yours, then finish. If you are stopping deliberately (work incomplete, a permission denial, a question for the lead), say so in your report and finish again: this check blocks only once.")
        exit 2
    }
}
catch { }
exit 0
