#Requires -Version 7.0
# PreToolUse (Bash|PowerShell), registered only in the frontmatter of the step-developer and step-reviewer agents (see
# README.md here). Blocks shell commands of a subagent that would touch the owner's real stack (compose project
# "personal-library", http://localhost:8080 for anything but GET, database port 55432), the shared e2e stack, liveTest or
# the user-scope API keys. It does nothing without agent_id in the input (the main conversation has none), so the lead is
# never affected even if it is registered elsewhere by mistake.
#
# It judges only what a command actually runs. The command is split into simple commands (outside quotes: newline, ";",
# "&&", "||", "|", "&", "{", "}"), bash heredoc bodies and PowerShell here-strings are dropped, and each simple command
# is read as a command word plus arguments. "pwsh -File x" / "pwsh x.ps1" / "bash x.sh" run x; "pwsh -Command '...'",
# "bash -c '...'", "cmd /c ..." and "Invoke-Expression '...'" are checked recursively. Arguments of other commands are
# data: "grep e2e.ps1", "Select-String -Pattern LiveTest", "python -c '... up.ps1 ...'" are not runs.
# It inspects the command text only: a script that itself calls up.ps1 is not caught.
# Fail safe: any problem in this script allows the command.
function Deny([string]$why) {
    [Console]::Error.WriteLine("Blocked by real-stack-guard: $why The real stack belongs to the lead. Use your own isolated stack: 'pl.ps1 e2e -Instance <name>' or 'scripts\e2e.ps1 -Instance <name>' (recreation: 'scripts\recreate.ps1 -E2e -Instance <name>'). If you believe this is a false block, do not work around it: say so in your report.")
    exit 2
}

# Removes bash heredoc bodies and PowerShell here-strings (data, not commands).
function Remove-Heredocs([string]$text) {
    $text = [regex]::Replace($text, "@'\r?\n[\s\S]*?\r?\n'@", "''")
    $text = [regex]::Replace($text, '@"\r?\n[\s\S]*?\r?\n"@', '""')
    $out = [Collections.Generic.List[string]]::new()
    $end = $null
    foreach ($line in ($text -split '\r?\n')) {
        if ($end) { if ($line.Trim() -eq $end) { $end = $null }; continue }
        $m = [regex]::Match($line, '<<-?\s*([''"]?)([A-Za-z_][A-Za-z0-9_]*)\1')
        if ($m.Success) { $end = $m.Groups[2].Value; $line = $line.Remove($m.Index, $m.Length) }
        $out.Add($line)
    }
    $out -join "`n"
}

# Splits a command line into simple commands; each is a list of tokens with quotes removed. A token remembers whether
# it was quoted (a quoted word is never a separator).
function Split-Commands([string]$text, [bool]$bash) {
    $cmds = [Collections.Generic.List[object]]::new()
    $toks = [Collections.Generic.List[string]]::new()
    $sb = [Text.StringBuilder]::new(); $inTok = $false
    $q = [char]0
    $n = $text.Length
    for ($i = 0; $i -lt $n; $i++) {
        $c = $text[$i]
        if ($q -ne [char]0) {
            if ($c -eq $q) {
                if (-not $bash -and $c -eq "'" -and $i + 1 -lt $n -and $text[$i + 1] -eq "'") { [void]$sb.Append("'"); $i++; continue }
                $q = [char]0; continue
            }
            if ($q -eq '"' -and $bash -and $c -eq '\' -and $i + 1 -lt $n) { [void]$sb.Append($text[$i + 1]); $i++; continue }
            if ($q -eq '"' -and -not $bash -and $c -eq '`' -and $i + 1 -lt $n) { [void]$sb.Append($text[$i + 1]); $i++; continue }
            [void]$sb.Append($c); continue
        }
        if ($c -eq "'" -or $c -eq '"') { $q = $c; $inTok = $true; continue }
        if ($bash -and $c -eq '\' -and $i + 1 -lt $n) {
            if ($text[$i + 1] -eq "`n") { $i++; continue }
            [void]$sb.Append($text[$i + 1]); $i++; $inTok = $true; continue
        }
        if (-not $bash -and $c -eq '`' -and $i + 1 -lt $n) {
            if ($text[$i + 1] -eq "`n" -or $text[$i + 1] -eq "`r") { $i++; continue }
            [void]$sb.Append($text[$i + 1]); $i++; $inTok = $true; continue
        }
        if ($c -eq '#' -and -not $inTok) {
            while ($i + 1 -lt $n -and $text[$i + 1] -ne "`n") { $i++ }
            continue
        }
        $sep = $false
        if ($c -eq "`n" -or $c -eq ';' -or $c -eq '|' -or $c -eq '{' -or $c -eq '}') { $sep = $true }
        elseif ($c -eq '&') {
            $prev = if ($i -gt 0) { $text[$i - 1] } else { [char]0 }
            $next = if ($i + 1 -lt $n) { $text[$i + 1] } else { [char]0 }
            if ($prev -ne '>' -and $prev -ne '<' -and $next -ne '>') { $sep = $true }
        }
        if ($sep) {
            if ($inTok) { $toks.Add($sb.ToString()); [void]$sb.Clear(); $inTok = $false }
            if ($toks.Count) { $cmds.Add(@($toks)); $toks.Clear() }
            continue
        }
        if ([char]::IsWhiteSpace($c)) {
            if ($inTok) { $toks.Add($sb.ToString()); [void]$sb.Clear(); $inTok = $false }
            continue
        }
        [void]$sb.Append($c); $inTok = $true
    }
    if ($inTok) { $toks.Add($sb.ToString()) }
    if ($toks.Count) { $cmds.Add(@($toks)) }
    , $cmds
}

function Get-Leaf([string]$t) { (($t -split '[\\/]')[-1]).ToLowerInvariant() }

# Commands whose arguments are data (patterns, paths, text). Nothing in their arguments is run.
$dataHeads = @('grep', 'egrep', 'fgrep', 'rg', 'ag', 'select-string', 'sls', 'findstr', 'cat', 'type', 'gc', 'get-content',
    'less', 'more', 'head', 'tail', 'git', 'echo', 'printf', 'write-host', 'write-output', 'write-error', 'sed', 'awk', 'wc',
    'ls', 'dir', 'get-childitem', 'gci', 'test-path', 'resolve-path', 'get-item', 'find', 'where-object', 'where', '?',
    'foreach-object', '%', 'select-object', 'select', 'sort-object', 'measure-object', 'out-string', 'format-table')

$script:depth = 0
function Test-Command([string]$text, [bool]$bash) {
    $script:depth++
    if ($script:depth -gt 4) { $script:depth--; return }
    foreach ($toks in (Split-Commands (Remove-Heredocs $text) $bash)) {
        Test-Simple @($toks) $bash
    }
    $script:depth--
}

function Test-Simple([string[]]$t, [bool]$bash) {
    # Skip prefixes that are not the command itself: call / dot-source operators, grouping, env assignments, wrappers.
    $k = 0
    while ($k -lt $t.Count) {
        $w = $t[$k].TrimStart('(').TrimEnd(')')
        if (-not $w -or $w -in @('&', '.', '!', '$', '@', 'then', 'do', 'else', 'nohup', 'time', 'exec', 'env', 'command', 'call', 'start', 'sudo')) { $k++; continue }
        if ($bash -and $w -match '^[A-Za-z_][A-Za-z0-9_]*=') { $k++; continue }
        if ($w -match '^(if|while|until|elif)$') { $k++; continue }
        break
    }
    if ($k -ge $t.Count) { return }
    $headRaw = $t[$k].TrimStart('(').TrimEnd(')')
    $argv = @(if ($k + 1 -lt $t.Count) { $t[($k + 1)..($t.Count - 1)] } else { @() })
    $head = Get-Leaf $headRaw
    $head = $head -replace '\.exe$', ''

    # Shell wrappers: find the script they run, or the command string they evaluate.
    if ($head -in @('pwsh', 'powershell', 'bash', 'sh', 'zsh', 'cmd')) {
        $isBash = $head -in @('bash', 'sh', 'zsh')
        for ($j = 0; $j -lt $argv.Count; $j++) {
            $a = $argv[$j]
            if ($a -match '^(-|/)(c|command|ec|encodedcommand)$' -and $head -ne 'cmd' -or ($head -eq 'cmd' -and $a -match '^/[ck]$')) {
                if ($a -match 'encoded') { return }
                $rest = $argv[($j + 1)..($argv.Count - 1)] -join ' '
                Test-Command $rest $isBash
                return
            }
            if ($a -match '^-(f|file)$') {
                if ($j + 1 -lt $argv.Count) { Test-Simple @($argv[($j + 1)..($argv.Count - 1)]) $isBash }
                return
            }
            if ($a -match '^-(executionpolicy|ep|workingdirectory|wd|configurationname|outputformat|of|inputformat|if|settingsfile|o)$') { $j++; continue }
            if ($a -match '^[-/]') { continue }
            Test-Simple @($argv[$j..($argv.Count - 1)]) $isBash
            return
        }
        return
    }
    if ($head -in @('invoke-expression', 'iex')) { Test-Command ($argv -join ' ') $bash; return }
    if ($head -in $dataHeads) { return }

    $all = $argv -join ' '
    $has = { param($rx) [bool]($argv | Where-Object { $_ -match $rx }) }

    switch -Regex ($head) {
        '^up\.ps1$' { Deny 'up.ps1 starts the real stack.' }
        '^recreate\.ps1$' {
            $inst = [bool]($all -match '(^|\s)-Instance(\s+|:)[A-Za-z0-9]')
            if (-not ((& $has '^-E2e(:\$true)?$') -and $inst)) {
                Deny 'recreate.ps1 is allowed only as "recreate.ps1 -E2e -Instance <name>"; without them it replaces the real or the shared e2e stack.'
            }
        }
        '^e2e\.ps1$' {
            if ($all -notmatch '(^|\s)-Instance(\s+|:)[A-Za-z0-9]') { Deny 'e2e.ps1 without -Instance uses the shared stack "pl-e2e".' }
        }
        '^gradlew(\.bat)?$' {
            if (& $has '^:?([\w.-]+:)*liveTest$') { Deny 'liveTest uses real API keys and is run by the lead only.' }
        }
        '^(psql|pg_dump|pg_dumpall|pg_restore|pg_isready)$' {
            if ($all -match '55432') { Deny "port 55432 is the owner's real database." }
        }
        '^(docker|docker-compose)$' { Test-Docker $head $argv }
        '^(curl|wget|invoke-restmethod|irm|invoke-webrequest|iwr|http|https|xh)$' {
            if ($all -match '(localhost|127\.0\.0\.1|host\.docker\.internal|\[::1\]):8080\b') {
                # curl/wget flags are case-sensitive (-d is data, -D is the header dump); PowerShell parameters are not.
                $write = $all -cmatch '(^|\s)(-X\s*|--request[\s=]+|--method[\s=]+)(?i:POST|PUT|PATCH|DELETE)\b' -or
                    $all -cmatch '(^|\s)(--data(-\w+)?|-d|--form|-F|-T|--upload-file|--json|--post-data|--post-file)(\s|=|$)' -or
                    $all -match '(^|\s)-Method(\s+|:)(POST|PUT|PATCH|DELETE)\b' -or
                    $all -match '(^|\s)-(Body|InFile)(\s|:|$)' -or
                    ($head -match '^(http|https|xh)$' -and $all -match '(^|\s)(POST|PUT|PATCH|DELETE)(\s|$)')
                if ($write) { Deny "writing to http://localhost:8080 changes the owner's data (HTTP GET is allowed)." }
            }
        }
    }
    # Any other command that connects to the real database port.
    if ($all -match '(^|[\s:=,])55432(\s|$|/)' -and ($all -match '(:|=)55432' -or $all -match '(^|\s)(-p|--port|-Port|-P)\s+55432')) {
        Deny "port 55432 is the owner's real database."
    }
}

function Test-Docker([string]$head, [string[]]$a) {
    $all = $a -join ' '
    $computed = $all -match '\$\(|`'
    $real = $all -match 'personal-library[-_]'
    $compose = $head -eq 'docker-compose'
    $rest = $a
    if (-not $compose) {
        # skip global docker options such as --context x
        $i = 0
        while ($i -lt $a.Count -and $a[$i] -match '^-') { if ($a[$i] -match '^--(context|host|config|log-level)$|^-[Hc]$') { $i++ }; $i++ }
        if ($i -ge $a.Count) { return }
        $verb = $a[$i].ToLowerInvariant()
        $rest = @(if ($i + 1 -lt $a.Count) { $a[($i + 1)..($a.Count - 1)] } else { @() })
        if ($verb -eq 'compose') { $compose = $true }
        else {
            $sub = if ($rest.Count) { $rest[0].ToLowerInvariant() } else { '' }
            if ($verb -eq 'container') { $verb = $sub; $sub = '' }
            if ($verb -in @('rm', 'stop', 'kill', 'restart', 'pause', 'start', 'exec', 'update', 'rename', 'unpause') -and ($real -or $computed)) {
                Deny 'this docker command acts on the real containers (or on a computed list of containers).'
            }
            if ($verb -eq 'prune' -or ($verb -eq 'system' -and $sub -eq 'prune') -or ($verb -in @('volume', 'network', 'image') -and $sub -eq 'prune')) {
                Deny 'this docker command can remove the real volumes, networks or containers.'
            }
            if ($verb -in @('volume', 'network') -and $sub -eq 'rm' -and ($real -or $computed)) {
                Deny 'this docker command can remove the real volumes, networks or containers.'
            }
            return
        }
    }
    # docker compose: find the project name and the verb.
    $proj = ''; $cverb = ''
    for ($i = 0; $i -lt $rest.Count; $i++) {
        $w = $rest[$i]
        if ($w -match '^(-p|--project-name)$') { if ($i + 1 -lt $rest.Count) { $proj = $rest[$i + 1] }; $i++; continue }
        if ($w -match '^(-p|--project-name)=?(.+)$') { $proj = $Matches[2]; continue }
        if ($w -match '^(-f|--file|--env-file|--profile|--project-directory|--ansi|--progress|--parallel)$') { $i++; continue }
        if ($w -match '^-') { continue }
        if (-not $cverb) { $cverb = $w.ToLowerInvariant() }
    }
    $readVerb = $cverb -in @('ps', 'logs', 'config', 'ls', 'version', 'images', 'port', 'top', 'events', '')
    if ($proj -notmatch '^pl-e2e-[A-Za-z0-9]' -and -not $readVerb) {
        Deny "'docker compose' acts on the real project (or the shared pl-e2e) unless it names your instance with -p pl-e2e-<name>."
    }
}

try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if (-not $in.agent_id) { exit 0 }
    $cmd = [string]$in.tool_input.command
    if (-not $cmd) { exit 0 }
    $bash = $in.tool_name -eq 'Bash'
    # Reading the user-scope API keys is checked on the whole text (it also runs inside "$(...)" of echo or
    # Write-Host), except in search commands, whose patterns may name it.
    # Matched on tokens, whose quotes are removed.
    $keyRx = 'GetEnvironmentVariables?\(\s*([''"]?[A-Z_]*API_KEY[''"]?\s*,\s*)?([''"]?User|\[EnvironmentVariableTarget\]::User)'
    if ($cmd -match $keyRx) {
        foreach ($toks in (Split-Commands (Remove-Heredocs $cmd) $bash)) {
            $h0 = Get-Leaf (@($toks | Where-Object { $_ -and $_ -notin @('&', '.') })[0])
            if ($h0 -in @('grep', 'egrep', 'fgrep', 'rg', 'select-string', 'sls', 'findstr', 'git', 'cat', 'get-content', 'gc', 'type')) { continue }
            if ((@($toks) -join ' ') -match $keyRx) { Deny 'subagents do not load the user-scope API keys.' }
        }
    }
    Test-Command $cmd $bash
}
catch { }
exit 0
