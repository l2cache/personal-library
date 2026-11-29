#Requires -Version 7.0
# TRIAL (see .claude/TRIAL.md). PreToolUse (Bash|PowerShell), registered only in the frontmatter of the step-developer and
# step-reviewer agents. Blocks shell commands of a subagent that would touch the owner's real stack (compose project
# "personal-library", http://localhost:8080 for anything but GET, database port 55432), the shared e2e stack, liveTest or
# the user-scope API keys. It does nothing without agent_id in the input (the main conversation has none), so the lead is
# never affected even if it is registered elsewhere by mistake.
# It inspects the command text only: a script that itself calls up.ps1 is not caught.
# Fail safe: any problem in this script allows the command.
function Deny([string]$why) {
    [Console]::Error.WriteLine("Blocked by real-stack-guard: $why The real stack belongs to the lead. Use your own isolated stack: 'pl.ps1 e2e -Instance <name>' or 'scripts\e2e.ps1 -Instance <name>' (recreation: 'scripts\recreate.ps1 -E2e -Instance <name>'). If you believe this is a false block, do not work around it: say so in your report.")
    exit 2
}
try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if (-not $in.agent_id) { exit 0 }
    $cmd = [string]$in.tool_input.command
    if (-not $cmd) { exit 0 }
    $reader = '^(cat|type|gc|get-content|less|more|head|tail|grep|rg|egrep|select-string|sls|sed\s+-n|awk|ls|dir|get-childitem|wc|git|echo|write-host|write-output|test-path|resolve-path|get-item)\b'
    foreach ($seg in ($cmd -split '(?:\r?\n|;|&&|\|\||\|)')) {
        $s = $seg.Trim().TrimStart('&', ' ', '(')
        if (-not $s) { continue }
        $isReader = $s -match $reader
        if (-not $isReader) {
            if ($s -match '(^|[\s\\/''"])up\.ps1\b') { Deny 'up.ps1 starts the real stack.' }
            if ($s -match '(^|[\s\\/''"])recreate\.ps1\b' -and -not ($s -match '\s-E2e\b' -and $s -match '\s-Instance\s+[''"]?[a-z0-9]')) {
                Deny 'recreate.ps1 is allowed only as "recreate.ps1 -E2e -Instance <name>"; without them it replaces the real or the shared e2e stack.'
            }
            if ($s -match '(^|[\s\\/''"])e2e\.ps1\b' -and $s -notmatch '\s-Instance\s+[''"]?[a-z0-9]') {
                Deny 'e2e.ps1 without -Instance uses the shared stack "pl-e2e".'
            }
            if ($s -match '55432') { Deny "port 55432 is the owner's real database." }
            if ($s -match '\bliveTest\b') { Deny 'liveTest uses real API keys and is run by the lead only.' }
            if ($s -match 'GetEnvironmentVariable\(\s*[''"][A-Z_]*API_KEY[''"]\s*,\s*[''"]User') { Deny 'subagents do not load the user-scope API keys.' }
        }
        if ($s -match '^docker(\.exe)?\s+compose\b') {
            $proj = if ($s -match '\s(-p|--project-name)[\s=]+[''"]?([^\s''"]+)') { $Matches[2] } else { '' }
            $readVerb = $s -match '\s(ps|logs|config|ls|version|images|port|top)\b'
            if ($proj -notmatch '^pl-e2e-[a-z0-9]' -and -not $readVerb) {
                Deny "'docker compose' acts on the real project (or the shared pl-e2e) unless it names your instance with -p pl-e2e-<name>."
            }
        }
        if ($s -match '^docker(\.exe)?\s+(container\s+)?(rm|stop|kill|restart|pause|start|exec|update|rename)\b' -and ($s -match 'personal-library[-_]' -or $s -match '\$\(')) {
            Deny 'this docker command acts on the real containers (or on a computed list of containers).'
        }
        if ($s -match '^docker(\.exe)?\s+(volume\s+(rm|prune)|system\s+prune|container\s+prune|network\s+(rm|prune)|image\s+prune)\b' -and ($s -match 'prune' -or $s -match 'personal-library[-_]' -or $s -match '\$\(')) {
            Deny 'this docker command can remove the real volumes, networks or containers.'
        }
        if ($s -match '(localhost|127\.0\.0\.1|host\.docker\.internal):8080\b' -and $s -match '(-X\s*[''"]?(POST|PUT|PATCH|DELETE)|--request\s+[''"]?(POST|PUT|PATCH|DELETE)|-Method\s+[''"]?(Post|Put|Patch|Delete)|\s--data(-\w+)?\b|\s-d\s|\s-Body\b|\s--form\b|\s-F\s|\s-T\s|--upload-file)') {
            Deny "writing to http://localhost:8080 changes the owner's data (HTTP GET is allowed)."
        }
    }
}
catch { }
exit 0
