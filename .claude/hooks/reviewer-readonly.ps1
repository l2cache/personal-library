#Requires -Version 7.0
# TRIAL (see .claude/TRIAL.md). PreToolUse (Write|Edit|NotebookEdit|Bash|PowerShell), registered only in the frontmatter of
# the step-reviewer agent: the reviewer reports, it never changes the repository. The agent definition already removes
# Write, Edit and NotebookEdit; this hook covers git commands and file-changing shell commands that name the repository.
# The repository root is derived from this script's location (<repo>/.claude/hooks), not from CLAUDE_PROJECT_DIR, which is
# the directory the lead session started in. Does nothing without agent_id (main conversation).
# Fail safe: any problem in this script allows the call.
function Deny([string]$why) {
    [Console]::Error.WriteLine("Blocked (the reviewer is read-only on the repository): $why Put scratch files in your session scratchpad directory, read old versions with 'git show <rev>:<path>', and report findings instead of fixing them.")
    exit 2
}
try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if (-not $in.agent_id) { exit 0 }
    $root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..')).TrimEnd('\', '/')
    if ($in.tool_name -in 'Write', 'Edit', 'NotebookEdit') {
        $p = [string]$(if ($in.tool_input.file_path) { $in.tool_input.file_path } else { $in.tool_input.notebook_path })
        if ($p) {
            $full = [IO.Path]::GetFullPath($p, [string]$(if ($in.cwd) { $in.cwd } else { $root }))
            if ($full.Equals($root, [StringComparison]::OrdinalIgnoreCase) -or $full.StartsWith($root + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
                Deny "$p is inside the repository."
            }
        }
        exit 0
    }
    $cmd = [string]$in.tool_input.command
    if (-not $cmd) { exit 0 }
    # The repository path as Windows ("D:\x\repo") or Git Bash ("/d/x/repo") spelling, not followed by more name
    # characters, so "personal-library-data" (where e2e instance folders live) does not count as the repository.
    $drive = [regex]::Escape($root.Substring(0, 1))
    $rest = ([regex]::Escape($root.Substring(2)) -replace '\\\\', '[\\/]')
    $rootRe = "(?:${drive}:|/${drive})${rest}(?=[\\/'`"\s]|$)"
    foreach ($seg in ($cmd -split '(?:\r?\n|;|&&|\|\|)')) {
        $s = $seg.Trim().TrimStart('&', ' ', '(')
        $gitPrefix = '^git(\.exe)?((\s+-C\s+("[^"]*"|''[^'']*''|\S+))|(\s+-c\s+\S+))*\s+'
        if ($s -match ($gitPrefix + '(add|commit|checkout|switch|reset|restore|stash|merge|rebase|clean|rm|mv|push|pull|cherry-pick|apply|revert|am|tag|update-index|update-ref|worktree\s+add)\b') -or
            $s -match ($gitPrefix + 'branch\s+(?!(--list|-l|-a|-r|-v|-vv|--all|--show-current|--contains|--merged|--no-merged)(\s|$))\S')) {
            Deny "'$s' changes the repository or its history."
        }
        if ($s -match '^(Set-Content|Add-Content|Out-File|New-Item|Remove-Item|Move-Item|Copy-Item|Rename-Item|Clear-Content|rm|mv|cp|touch|del|erase|ni|ri|mi|sc|ac|tee|sed\s+-i|truncate)\b' -and $s -match $rootRe) {
            Deny "'$s' changes files inside the repository."
        }
        if ($s -match '>>?\s*[''"]?' + $rootRe) { Deny "the redirection writes into the repository." }
    }
}
catch { }
exit 0
