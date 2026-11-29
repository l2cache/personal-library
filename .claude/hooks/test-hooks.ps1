#Requires -Version 7.0
# Runs every hook script in this directory against synthetic hook input and checks the exit code (0 = allow,
# 2 = block). Run: pwsh -NoProfile -File .claude/hooks/test-hooks.ps1   Exit code = number of failed cases.
# The exit-check cases use a throw-away git repository under %TEMP%; nothing in the real repository is touched.
$ErrorActionPreference = 'Stop'
$h = $PSScriptRoot
$script:failed = 0; $script:count = 0
function T([string]$script, $obj, [int]$expect, [string[]]$extra = @(), [string]$dir = $h) {
    $json = $obj | ConvertTo-Json -Depth 6 -Compress
    $err = $json | pwsh -NoProfile -File (Join-Path $dir $script) @extra 2>&1 | Out-String
    $code = $LASTEXITCODE
    $script:count++
    $ok = $code -eq $expect
    if (-not $ok) { $script:failed++ }
    $show = if ($obj.tool_input.command) { $obj.tool_input.command } elseif ($obj.tool_input.file_path) { "$($obj.tool_name) $($obj.tool_input.file_path)" } else { $json }
    $show = ($show -replace '\s+', ' '); $show = $show.Substring(0, [Math]::Min(100, $show.Length))
    '{0,-4} {1,-24} want {2} got {3} {4} :: {5}' -f $(if ($ok) { 'ok' } else { 'FAIL' }), $script, $expect, $code, $(if ($obj.agent_id) { '[sub] ' } else { '[lead]' }), $show
    if (-not $ok -and $err.Trim()) { "     stderr: $($err.Trim())" }
}
function Sub([string]$tool, [string]$cmd, [string]$type = 'step-developer') { @{ agent_id = 'a1'; agent_type = $type; tool_name = $tool; tool_input = @{ command = $cmd } } }
function Lead([string]$tool, [string]$cmd) { @{ tool_name = $tool; tool_input = @{ command = $cmd } } }

'--- block-large-heredoc (all sessions)'
$long = "cat > a.txt <<'EOF'`n" + ('x' * 8000) + "`nEOF"
T 'block-large-heredoc.ps1' (Lead 'Bash' $long) 2
T 'block-large-heredoc.ps1' (Sub 'Bash' $long) 2
T 'block-large-heredoc.ps1' (Lead 'Bash' "cat > a <<'EOF'`nhi`nEOF") 0
T 'block-large-heredoc.ps1' (Lead 'Bash' ('echo ' + 'x' * 9000)) 0
T 'block-large-heredoc.ps1' (Lead 'Bash' ('git commit -F - <<EOF' + "`n" + ('y' * 3000) + "`nEOF")) 0
T 'block-large-heredoc.ps1' @{ tool_input = @{} } 0
T 'block-large-heredoc.ps1' 'not json' 0

'--- real-stack-guard: the lead (no agent_id) is never blocked'
foreach ($c in @('pwsh .\scripts\up.ps1', 'cd personal-library-application; .\scripts\up.ps1', '.\scripts\recreate.ps1 -WipeCache',
        'docker start personal-library-postgres-1 personal-library-service-1', 'docker compose down',
        'curl -X POST http://localhost:8080/api/books -F file=@a.pdf', 'Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/x -Body $b',
        '.\gradlew.bat liveTest', 'git commit -m "Step 16: x"')) {
    T 'real-stack-guard.ps1' (Lead 'PowerShell' $c) 0
}
'--- real-stack-guard: subagent, blocked'
foreach ($c in @('pwsh .\scripts\up.ps1', '& D:\projects\PERSONAL-LIBRARY\personal-library\personal-library-application\scripts\up.ps1',
        'cd /d/projects/PERSONAL-LIBRARY/personal-library/personal-library-application && pwsh -File scripts/up.ps1',
        '.\scripts\recreate.ps1 -WipeCache', '.\scripts\recreate.ps1 -E2e -WipeCache', 'pwsh .\scripts\e2e.ps1',
        'docker compose down', 'docker compose up -d', 'docker compose -p personal-library up -d', 'docker compose -p pl-e2e down',
        'docker rm -f personal-library-postgres-1', 'docker start personal-library-service-1', 'docker stop $(docker ps -q)',
        'docker exec personal-library-postgres-1 psql -U personal_library -c "delete from book"', 'docker volume prune -f',
        'docker system prune -f', 'docker volume rm personal-library_pgdata',
        'psql -h localhost -p 55432 -U x', 'curl -X POST http://localhost:8080/api/books -d x', 'curl -s -XDELETE http://127.0.0.1:8080/api/books/1',
        'Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/x -Body $b', 'Invoke-WebRequest http://localhost:8080/api/books/1 -Method Delete',
        '.\gradlew.bat liveTest', 'cd personal-library-service; .\gradlew.bat liveTest --tests "*GenerationLiveTest"',
        '$k = [Environment]::GetEnvironmentVariable(''PL_ANTHROPIC_API_KEY'',''User'')')) {
    T 'real-stack-guard.ps1' (Sub 'PowerShell' $c) 2
}
T 'real-stack-guard.ps1' (Sub 'Bash' 'docker compose down' 'step-reviewer') 2
'--- real-stack-guard: subagent, ordinary work allowed'
foreach ($c in @('pwsh .\scripts\recreate.ps1 -E2e -Instance s16 -WipeCache', 'pwsh .\scripts\e2e.ps1 -Instance s16',
        'pwsh -NoProfile -File D:\projects\PERSONAL-LIBRARY\personal-library\.claude\skills\pl-verify\scripts\pl.ps1 e2e -Instance s16',
        'pwsh -NoProfile -File .claude/skills/pl-verify/scripts/pl.ps1 cleanup -Instance r16',
        'Get-Content scripts\up.ps1', 'cat scripts/recreate.ps1 | head -20', 'grep -n "55432" compose.yaml', 'Select-String -Path compose.yaml -Pattern 55432',
        'git log --oneline -5 -- personal-library-application/scripts/up.ps1', 'git commit -m "Step 16: e2e.ps1 and up.ps1 docs"',
        'docker compose ps', 'docker compose logs service', 'docker compose -p pl-e2e-s16 -f compose.yaml -f compose.e2e.yaml down --volumes',
        'docker ps -a --format "{{.Names}}"', 'docker logs personal-library-service-1 --tail 50', 'docker rm -f pl-e2e-s16-postgres-1',
        'curl -s http://localhost:8080/api/books', 'Invoke-RestMethod http://localhost:8080/api/system/info', 'curl -s http://localhost:18560/api/books -X POST -d x',
        '.\gradlew.bat check --rerun-tasks', '.\gradlew.bat cleanTest test --tests "*LiveTestSupportTest"', 'npm run check', 'setup.ps1',
        'Write-Host "the key is set: $([bool]$env:PL_ANTHROPIC_API_KEY)"', 'git status --short')) {
    T 'real-stack-guard.ps1' (Sub 'PowerShell' $c) 0
}
T 'real-stack-guard.ps1' @{ agent_id = 'a1'; tool_name = 'Bash'; tool_input = @{} } 0
T 'real-stack-guard.ps1' 'garbage' 0

'--- reviewer-readonly'
$repo = [IO.Path]::GetFullPath((Join-Path $h '..\..'))
T 'reviewer-readonly.ps1' @{ agent_id = 'a1'; tool_name = 'Write'; tool_input = @{ file_path = (Join-Path $repo 'a.txt') } } 2
T 'reviewer-readonly.ps1' @{ agent_id = 'a1'; tool_name = 'Edit'; tool_input = @{ file_path = (Join-Path $repo 'personal-library-service\build.gradle.kts') } } 2
T 'reviewer-readonly.ps1' @{ agent_id = 'a1'; tool_name = 'Write'; tool_input = @{ file_path = 'C:\Users\anato\AppData\Local\Temp\claude\x\scratchpad\notes.md' } } 0
T 'reviewer-readonly.ps1' @{ agent_id = 'a1'; tool_name = 'Write'; tool_input = @{ file_path = (Join-Path (Split-Path -Parent $repo) 'personal-library-data\x.txt') } } 0
T 'reviewer-readonly.ps1' @{ tool_name = 'Write'; tool_input = @{ file_path = (Join-Path $repo 'a.txt') } } 0
foreach ($c in @('git status --short; git commit -m x', 'git add -A', 'git -C D:/projects/PERSONAL-LIBRARY/personal-library checkout HEAD~1', 'git stash',
        'git restore .', 'git reset --hard', 'git branch fix-x', 'git worktree add ../x', 'git -c core.autocrlf=false commit -m x',
        "Set-Content -Path $repo\x.txt -Value 1", "Remove-Item $repo\personal-library-ui\src\x.ts", 'echo hi > /d/projects/PERSONAL-LIBRARY/personal-library/x.txt',
        "sed -i 's/a/b/' /d/projects/PERSONAL-LIBRARY/personal-library/CLAUDE.md")) {
    T 'reviewer-readonly.ps1' (Sub 'PowerShell' $c 'step-reviewer') 2
}
foreach ($c in @('git -C D:/x log -3; git diff a..b', 'git show HEAD~2:CLAUDE.md', 'git branch --show-current', 'git branch -a', 'git status --short',
        'git log --format=%s -5', 'git diff --stat 5fae00e..HEAD', '.\gradlew.bat check --rerun-tasks',
        'Remove-Item -Recurse -Force D:\projects\PERSONAL-LIBRARY\personal-library-data\e2e-instances\r16',
        'Set-Content -Path C:\Users\anato\AppData\Local\Temp\x.txt -Value 1', "Get-Content $repo\CLAUDE.md | Select-Object -First 5")) {
    T 'reviewer-readonly.ps1' (Sub 'PowerShell' $c 'step-reviewer') 0
}
T 'reviewer-readonly.ps1' (Lead 'Bash' 'git commit -m "Step 16: x"') 0

'--- docs-lint (all sessions; PostToolUse, exit 2 = message to Claude)'
$doc = Join-Path $repo 'personal-library-service\documentation\x\topic.md'
T 'docs-lint.ps1' @{ tool_name = 'Write'; tool_input = @{ file_path = $doc; content = "# Topic`nThe cache is read first.`nA later step will add search.`n" } } 2
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; old_string = 'a'; new_string = 'Highlights were fixed in Step 13.' } } 2
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; new_string = 'Search will be added once the index exists.' } } 2
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; new_string = 'See ../../delivery/steps.md for the plan.' } } 2
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; new_string = 'TODO describe the lease.' } } 2
T 'docs-lint.ps1' @{ tool_name = 'Write'; tool_input = @{ file_path = $doc; content = "# Topic`nThe cache is read first.`n" } } 0
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; new_string = 'A failed answer keeps the text written so far; a submit that is not yet confirmed shows its detail.' } } 0
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc; new_string = '`EmbeddingPlanner` (step 1) turns every planned request into one `EmbeddingWork`; the next stage reads it.' } } 0
T 'docs-lint.ps1' @{ tool_name = 'Write'; tool_input = @{ file_path = (Join-Path $repo 'delivery\steps.md'); content = 'Step 16 will be added later.' } } 0
T 'docs-lint.ps1' @{ tool_name = 'Write'; tool_input = @{ file_path = (Join-Path $repo 'personal-library-service\src\main\java\X.java'); content = '// TODO later step' } } 0
T 'docs-lint.ps1' @{ tool_name = 'Edit'; tool_input = @{ file_path = $doc } } 0

'--- subagent-exit-check (throw-away repository)'
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ("pl-hooktest-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$fake = Join-Path $sandbox 'personal-library'
$fakeHooks = Join-Path $fake '.claude\hooks'
New-Item -ItemType Directory -Force $fakeHooks | Out-Null
Copy-Item (Join-Path $h 'subagent-exit-check.ps1') $fakeHooks
git -C $fake init -q -b master 2>$null; git -C $fake config user.email t@t; git -C $fake config user.name t
'x' | Set-Content (Join-Path $fake 'a.txt'); git -C $fake add -A 2>$null; git -C $fake commit -q -m 'Step 16: first' 2>$null
$stop = @{ hook_event_name = 'SubagentStop'; agent_id = 'a1'; stop_hook_active = $false; background_tasks = @() }
$e2eNow = @(docker ps -a --filter 'name=pl-e2e-' --format '{{.Names}}' 2>$null | Where-Object { $_ })
if ($e2eNow.Count) { "note: pl-e2e containers exist on this machine ($($e2eNow -join ', ')); the 'clean' cases below expect 2" }
$clean = if ($e2eNow.Count) { 2 } else { 0 }
T 'subagent-exit-check.ps1' $stop $clean @('-Role', 'developer') $fakeHooks
T 'subagent-exit-check.ps1' $stop $clean @('-Role', 'reviewer') $fakeHooks
T 'subagent-exit-check.ps1' @{ hook_event_name = 'SubagentStop'; agent_id = 'a1'; stop_hook_active = $false; background_tasks = @(@{ id = 'b1'; description = 'gradle' }) } 2 @('-Role', 'reviewer') $fakeHooks
'y' | Set-Content (Join-Path $fake 'b.txt')
T 'subagent-exit-check.ps1' $stop 2 @('-Role', 'developer') $fakeHooks
T 'subagent-exit-check.ps1' @{ hook_event_name = 'SubagentStop'; stop_hook_active = $true } 0 @('-Role', 'developer') $fakeHooks
T 'subagent-exit-check.ps1' @{ stop_hook_active = $false } 0 @('-Role', 'developer') $fakeHooks
git -C $fake add b.txt 2>$null; git -C $fake commit -q -m 'fix things' 2>$null
T 'subagent-exit-check.ps1' $stop 2 @('-Role', 'developer') $fakeHooks
T 'subagent-exit-check.ps1' $stop $clean @('-Role', 'reviewer') $fakeHooks
git -C $fake commit -q --allow-empty -m 'Step 16b: review fixes' 2>$null
T 'subagent-exit-check.ps1' $stop $clean @('-Role', 'developer') $fakeHooks
New-Item -ItemType Directory -Force (Join-Path $sandbox 'personal-library-data\e2e-instances\s16') | Out-Null
T 'subagent-exit-check.ps1' $stop 2 @('-Role', 'developer') $fakeHooks
Remove-Item -Recurse -Force (Join-Path $sandbox 'personal-library-data')
T 'subagent-exit-check.ps1' 'garbage' 0 @('-Role', 'developer') $fakeHooks
Remove-Item -Recurse -Force $sandbox

"$($script:count - $script:failed) of $($script:count) cases passed"
exit $script:failed
