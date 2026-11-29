#Requires -Version 7.0
# PostToolUse (Write|Edit). documentation/ describes implemented behavior only (.claude/rules/documentation.md). Flags
# plan-hinting wording in the text that was just written: Write's content, Edit's new_string (not the rest of the file,
# so existing text is not re-reported on every edit). The tool has already run; exit 2 only puts the message in front of
# Claude. Calibrated on the 60 documentation files of the repository: "so far", "not yet" and "planned" are left out
# because the docs use them for domain states ("the text written so far"). Fail safe: any problem allows.
try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    $p = [string]$in.tool_input.file_path
    if ($p -notmatch '[\\/]documentation[\\/].+\.md$') { exit 0 }
    $text = if ($in.tool_name -eq 'Edit') { [string]$in.tool_input.new_string } else { [string]$in.tool_input.content }
    if (-not $text) { exit 0 }
    # Case-insensitive patterns.
    $patterns = @(
        '\b(later|future|next|upcoming|subsequent)\s+(step|iteration|release|phase)s?\b',
        '\bwill\s+(later\s+)?(be\s+)?(added|implemented|supported|replaced|extracted|moved|introduced|built|delivered)\b',
        '\b(for now|to be done|not implemented yet|until then|in the future)\b',
        '\bdelivery[\\/]|steps\.md\b'
    )
    # Case-sensitive: delivery step references ("Step 12", "Step 03b") and work markers.
    $casePatterns = @('\bStep \d+[a-z]?\b', '\b(TODO|FIXME|TBD)\b')
    $hits = @()
    $n = 0
    foreach ($line in ($text -split '\r?\n')) {
        $n++
        $hit = $false
        foreach ($re in $patterns) { if ($line -match $re) { $hit = $true; break } }
        if (-not $hit) { foreach ($re in $casePatterns) { if ($line -cmatch $re) { $hit = $true; break } } }
        if ($hit) {
            $t = $line.Trim()
            $hits += "  written line ${n}: $($t.Substring(0, [Math]::Min(140, $t.Length)))"
        }
    }
    if ($hits.Count -gt 0) {
        $shown = $hits | Select-Object -First 10
        [Console]::Error.WriteLine("documentation lint ($p): plan-hinting or delivery wording in the text just written (rule: .claude/rules/documentation.md). documentation/ states implemented facts in the present tense, without step numbers or plans. Reword these lines; if one is a false positive, reword it anyway so it cannot read as a plan.`n" + ($shown -join "`n"))
        exit 2
    }
}
catch { }
exit 0
