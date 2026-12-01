#Requires -Version 7.0
# Runs every hook script in this directory against synthetic hook input and checks the exit code (0 = allow,
# 2 = block). Run: pwsh -NoProfile -File .claude/hooks/test-hooks.ps1   Exit code = number of failed cases.
# The exit-check cases use throw-away git repositories and fake transcripts under %TEMP%; nothing in the real repository
# is touched, and docker is not asked (PL_EXIT_CHECK_DOCKER_NAMES stands in for "docker ps -a").
$ErrorActionPreference = 'Stop'
$h = $PSScriptRoot
$script:failed = 0; $script:count = 0
function T([string]$script, $obj, [int]$expect, [string[]]$extra = @(), [string]$dir = $h, [string]$label = '') {
    $json = $obj | ConvertTo-Json -Depth 6 -Compress
    $err = $json | pwsh -NoProfile -File (Join-Path $dir $script) @extra 2>&1 | Out-String
    $code = $LASTEXITCODE
    $script:count++
    $ok = $code -eq $expect
    if (-not $ok) { $script:failed++ }
    $show = if ($label) { $label } elseif ($obj.tool_input.command) { $obj.tool_input.command } elseif ($obj.tool_input.file_path) { "$($obj.tool_name) $($obj.tool_input.file_path)" } else { $json }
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
foreach ($c in @('.\scripts\e2e.ps1 -Scenario requirements', 'cd personal-library-application; pwsh -File .\scripts\e2e.ps1',
        'ls; .\scripts\e2e.ps1', 'pwsh -NoProfile -Command "& .\scripts\up.ps1"', 'pwsh -NoProfile -Command ".\scripts\recreate.ps1 -WipeCache"',
        '& ''D:\projects\PERSONAL-LIBRARY\personal-library\personal-library-application\scripts\up.ps1''',
        'Get-ChildItem x | ForEach-Object { .\scripts\up.ps1 }', 'Invoke-Expression ".\scripts\e2e.ps1"',
        'docker compose -f compose.yaml -f compose.e2e.yaml up -d', 'docker compose --project-name personal-library restart service',
        'docker container stop personal-library-service-1', 'docker network prune -f',
        'Test-NetConnection localhost -Port 55432', 'curl -XPOST localhost:8080/api/books --data-binary "@a.pdf"',
        '.\gradlew.bat :liveTest --tests "*BatchLiveTest"',
        '[Environment]::GetEnvironmentVariable("PL_OPENAI_API_KEY", "User")',
        'Write-Host "$([Environment]::GetEnvironmentVariable(''PL_VOYAGE_API_KEY'',''User''))"')) {
    T 'real-stack-guard.ps1' (Sub 'PowerShell' $c) 2
}
foreach ($c in @('docker-compose down', 'grep -q x CLAUDE.md && ./scripts/up.ps1', 'cd personal-library-service && ./gradlew liveTest',
        'PGPASSWORD=x psql "postgresql://u@localhost:55432/db" -c "select 1"', 'bash -c "pwsh ./scripts/e2e.ps1"',
        'curl -s -X DELETE http://localhost:8080/api/books/1 2>&1 | head', "cat a.txt; pwsh -File scripts/recreate.ps1 -E2e")) {
    T 'real-stack-guard.ps1' (Sub 'Bash' $c) 2
}
'--- real-stack-guard: subagent, text that only mentions a script or a tool is not a run (false positives seen)'
foreach ($c in @('Select-String -Path CLAUDE.md -Pattern ''e2e.ps1''', 'Get-Content scripts\e2e.ps1 | Select-String Instance',
        'Select-String -Path personal-library-service\build.gradle.kts -Pattern ''liveTest''', 'Get-ChildItem -Recurse -Filter *LiveTest*.java',
        'git grep -n "e2e.ps1"', 'git commit -m "Hooks: e2e.ps1 needs -Instance; docker compose down"', 'Get-Content x | Where-Object { $_ -match ''55432'' }',
        '$env:PL_BASE_URL=''http://localhost:18560''; pwsh -NoProfile -File .\scripts\e2e.ps1 -Instance s16', 'pwsh -Command "& .\scripts\e2e.ps1 -Instance s16"',
        'docker compose -p pl-e2e-s16 up -d', 'Select-String -Path scripts\up.ps1 -Pattern "GetEnvironmentVariable\(''PL_ANTHROPIC_API_KEY'',''User''\)"',
        'Write-Host "e2e.ps1 -> up.ps1 -> liveTest"')) {
    T 'real-stack-guard.ps1' (Sub 'PowerShell' $c) 0
}
foreach ($c in @('grep -n "e2e.ps1" CLAUDE.md', 'rg "e2e\.ps1" personal-library-application/scripts', 'grep -rn "LiveTest" personal-library-service/src',
        "rg -l 'liveTest|LiveTest' .", 'git log --oneline | grep -i e2e.ps1', 'cat personal-library-application/scripts/up.ps1',
        "python -c `"import pathlib; p=pathlib.Path('CLAUDE.md'); p.write_text(p.read_text().replace('e2e.ps1', 'e2e.ps1 -Instance s16'))`"",
        "python3 - <<'EOF'`nimport pathlib`np = pathlib.Path('CLAUDE.md')`np.write_text(p.read_text().replace('scripts/e2e.ps1', 'scripts/e2e.ps1 -Instance s16'))`nprint('gradlew liveTest; docker compose down')`nEOF",
        "cat > notes.txt <<'EOF'`nrun ./scripts/up.ps1, then docker compose down and ./gradlew liveTest`nEOF", 'echo "docker compose down"',
        'curl -s -D - http://localhost:8080/api/books', "sed -n '1,40p' personal-library-application/scripts/recreate.ps1",
        "grep -n `"GetEnvironmentVariable('PL_ANTHROPIC_API_KEY','User')`" personal-library-application/scripts/up.ps1")) {
    T 'real-stack-guard.ps1' (Sub 'Bash' $c) 0
}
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

'--- subagent-exit-check (throw-away repositories and fake transcripts under %TEMP%)'
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ("pl-hooktest-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$fake = Join-Path $sandbox 'personal-library'           # "master": where the hook script lives
$wt = Join-Path $sandbox 'worktree-a'                    # another directory an agent works in
$fakeHooks = Join-Path $fake '.claude\hooks'
New-Item -ItemType Directory -Force $fakeHooks, $wt | Out-Null
Copy-Item (Join-Path $h 'subagent-exit-check.ps1') $fakeHooks
foreach ($r in $fake, $wt) {
    git -C $r init -q -b master 2>$null; git -C $r config user.email t@t; git -C $r config user.name t
    'x' | Set-Content (Join-Path $r 'a.txt'); git -C $r add -A 2>$null; git -C $r commit -q -m 'fix things' 2>$null
}
$env:PL_EXIT_CHECK_STATE_DIR = Join-Path $sandbox 'state'
$env:PL_EXIT_CHECK_DOCKER_NAMES = ','                    # no containers (a non-empty value means: do not ask docker)
$tdir = Join-Path $sandbox 'transcripts'; New-Item -ItemType Directory -Force $tdir | Out-Null
$script:n = 0
# Writes a fake subagent transcript and returns the SubagentStop input for a fresh agent id.
function Stop([object[]]$records, [string]$cwd = $fake, [switch]$NoTranscript) {
    $script:n++
    $id = "a$($script:n)x"
    $path = Join-Path $tdir "agent-$id.jsonl"
    if (-not $NoTranscript) {
        $lines = foreach ($r in $records) { $r.agentId = $id; if (-not $r.cwd) { $r.cwd = $cwd }; $r | ConvertTo-Json -Depth 10 -Compress }
        Set-Content -Path $path -Value (@('{"type":"summary"}') + @($lines))
    }
    @{ hook_event_name = 'SubagentStop'; agent_id = $id; agent_type = 'step-developer'; stop_hook_active = $false; cwd = $fake
        session_id = 's1'; transcript_path = (Join-Path $sandbox 'session.jsonl'); agent_transcript_path = $(if ($NoTranscript) { $null } else { $path }) }
}
function Use([string]$name, $toolInput, [string]$tuid = ('tu' + [guid]::NewGuid().ToString('N').Substring(0, 6))) {
    @{ type = 'assistant'; message = @{ role = 'assistant'; content = @(@{ type = 'tool_use'; id = $tuid; name = $name; input = $toolInput }) } }
}
function Result([string]$tuid, [string]$text) {
    @{ type = 'user'; message = @{ role = 'user'; content = @(@{ type = 'tool_result'; tool_use_id = $tuid; content = $text }) } }
}
function Notice([string]$task, [string]$status, [string]$what = 'Background command "x"') {
    @{ type = 'attachment'; attachment = @{ type = 'queued_command'; prompt = "<task-notification>`n<task-id>$task</task-id>`n<status>$status</status>`n<summary>$what $status</summary>`n</task-notification>" } }
}
function X($obj, [int]$expect, [string]$label, [string]$role = 'developer') { T 'subagent-exit-check.ps1' $obj $expect @('-Role', $role) $fakeHooks $label }

X (Stop @((Use 'Bash' @{ command = 'git status' }))) 0 'clean, nothing pending'
X (Stop @((Use 'Bash' @{ command = 'git status' }))) 0 'clean, reviewer' 'reviewer'
X (Stop @((Use 'Bash' @{ command = 'git log -1' }))) 0 'last subject "fix things" is not judged (commit-subject rule dropped)'

# Background tasks
X (Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b1. Output is being written to: x'))) 2 'background command still running'
X (Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b1. Output'), (Notice 'b1' 'completed'))) 0 'background command completed'
X (Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b1. Output'), (Notice 'b1' 'failed'))) 0 'background command failed (ended)'
X (Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b1. Output'), (Use 'TaskStop' @{ task_id = 'b1' }))) 0 'background command stopped with TaskStop'
X (Stop @((Use 'Monitor' @{ command = 'until grep -q done x; do sleep 5; done'; description = 'wait' } 'tu2'), (Result 'tu2' 'Monitor started (task m1, expires in 15m unless the source ends first)'), (Notice 'm1' 'completed' 'Monitor "wait" stream ended'))) 0 'ended monitor is not counted'
X (Stop @((Use 'Monitor' @{ command = 'tail -f x'; description = 'watch' } 'tu2'), (Result 'tu2' 'Monitor started (task m2, expires in 15m)'))) 0 'a monitor without an end notice is not counted either'

# Dirty trees
'y' | Set-Content (Join-Path $fake 'other-agent.txt')
X (Stop @((Use 'Write' @{ file_path = (Join-Path $wt 'a.txt'); content = 'x' })) $wt) 0 'parallel agent''s dirty file in another directory (hook cwd) is not blamed'
X (Stop @((Use 'Bash' @{ command = 'git diff' })) $fake) 0 'another agent''s untouched dirty file in the same tree is not blamed'
X (Stop @((Use 'Bash' @{ command = 'cat other-agent.txt' })) $fake) 0 'reviewer who only read the file is not blamed' 'reviewer'
X (Stop @() -NoTranscript) 2 'no transcript: whole git status of the cwd repository'
Remove-Item (Join-Path $fake 'other-agent.txt')
'z' | Set-Content (Join-Path $wt 'mine.txt')
X (Stop @((Use 'Write' @{ file_path = (Join-Path $wt 'mine.txt'); content = 'z' })) $wt) 2 'own uncommitted file in its worktree'
X (Stop @((Use 'PowerShell' @{ command = "git -C $wt status; Remove-Item a.txt; Set-Content mine.txt z" })) $wt) 2 'developer named the file in a shell command'
git -C $wt add mine.txt 2>$null; git -C $wt commit -q -m 'any subject' 2>$null
X (Stop @((Use 'Write' @{ file_path = (Join-Path $wt 'mine.txt'); content = 'z' })) $wt) 0 'own file committed'

# Derived transcript path: transcript_path\subagents\agent-<id>.jsonl
$sess = Join-Path $sandbox 'sess'; New-Item -ItemType Directory -Force (Join-Path $sess 'subagents') | Out-Null
$o = Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b9. Output'))
Move-Item $o.agent_transcript_path (Join-Path $sess "subagents\agent-$($o.agent_id).jsonl")
$o.agent_transcript_path = $null; $o.transcript_path = "$sess.jsonl"
X $o 2 'agent transcript found next to transcript_path'

# e2e leftovers
$data = Join-Path $sandbox 'personal-library-data\e2e-instances'
$e2e = Use 'PowerShell' @{ command = 'pwsh -NoProfile -File D:\x\.claude\skills\pl-verify\scripts\pl.ps1 e2e -Instance s16' }
$env:PL_EXIT_CHECK_DOCKER_NAMES = 'pl-e2e-r16-service-1,pl-e2e-r16-postgres-1,pl-e2e-s160-service-1'
New-Item -ItemType Directory -Force (Join-Path $data 'r16') | Out-Null
X (Stop @($e2e)) 0 'another instance''s containers and folder are not blamed'
X (Stop @((Use 'Bash' @{ command = 'grep -n "Instance r16" notes.txt' }))) 0 'mentioning another instance is not starting it'
$env:PL_EXIT_CHECK_DOCKER_NAMES = 'pl-e2e-s16-service-1,pl-e2e-r16-service-1'
X (Stop @($e2e)) 2 'own instance''s containers remain'
$env:PL_EXIT_CHECK_DOCKER_NAMES = ','
New-Item -ItemType Directory -Force (Join-Path $data 's16') | Out-Null
X (Stop @($e2e)) 2 'own instance''s folder remains'
X (Stop @((Use 'Bash' @{ command = 'cd personal-library-application && pwsh ./scripts/e2e.ps1 -Instance s16 -Scenario requirements' }))) 2 'own instance started with e2e.ps1'
Remove-Item -Recurse -Force (Join-Path $data 's16')
X (Stop @($e2e)) 0 'own instance torn down'

# Once per agent
$again = Stop @((Use 'PowerShell' @{ command = 'pl.ps1 check'; run_in_background = $true } 'tu1'), (Result 'tu1' 'Command running in background with ID: b1. Output'))
X $again 2 'first stop fires'
X $again 0 'second stop of the same agent does not fire again'
X $again 0 'third stop does not fire either'
$again.stop_hook_active = $true; $again.agent_id = 'fresh1'
X $again 0 'stop_hook_active'
X @{ stop_hook_active = $false } 0 'no hook_event_name'
T 'subagent-exit-check.ps1' 'garbage' 0 @('-Role', 'developer') $fakeHooks 'garbage input'
Remove-Item Env:PL_EXIT_CHECK_STATE_DIR, Env:PL_EXIT_CHECK_DOCKER_NAMES
Remove-Item -Recurse -Force $sandbox

"$($script:count - $script:failed) of $($script:count) cases passed"
exit $script:failed
