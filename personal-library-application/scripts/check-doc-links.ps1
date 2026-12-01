#Requires -Version 7.0
<#
.SYNOPSIS
  Checks the documentation of the repository: every relative Markdown link resolves to an existing file (and, when it has
  a #fragment, to an existing heading), and every topic file under a part's documentation directory is reachable from
  that part's documentation/index.md.
.DESCRIPTION
  Files checked: the three documentation directories (service, ui, application), the repository CLAUDE.md and README.md,
  and .claude/rules/*.md. Links inside code spans and fenced code blocks are ignored. External links (http, https,
  mailto) are not followed. Exit code 0: nothing broken; 1: problems listed.
.EXAMPLE
  .\scripts\check-doc-links.ps1
#>
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$parts = 'personal-library-service', 'personal-library-ui', 'personal-library-application'

function Get-Slug([string]$heading) {
    # The anchor GitHub makes of a heading: lower case, punctuation removed, spaces to hyphens.
    $text = $heading.Trim().ToLowerInvariant() -replace '`', '' -replace '\[([^\]]*)\]\([^)]*\)', '$1'
    $text = [regex]::Replace($text, '[^\p{L}\p{N} _-]', '')
    return ($text -replace ' ', '-')
}

function Get-Body([string]$file) {
    # The text of a Markdown file without fenced code blocks and code spans (links there are examples).
    $inFence = $false
    $lines = foreach ($line in Get-Content -LiteralPath $file) {
        if ($line -match '^\s*(```|~~~)') { $inFence = -not $inFence; continue }
        if (-not $inFence) { $line -replace '`[^`]*`', '' }
    }
    return , @($lines)
}

$anchors = @{}
function Get-Anchors([string]$file) {
    if (-not $anchors.ContainsKey($file)) {
        $set = [System.Collections.Generic.HashSet[string]]::new()
        $inFence = $false
        foreach ($line in Get-Content -LiteralPath $file) {
            if ($line -match '^\s*(```|~~~)') { $inFence = -not $inFence; continue }
            if (-not $inFence -and $line -match '^#{1,6}\s+(.*)$') { [void]$set.Add((Get-Slug $Matches[1])) }
        }
        $anchors[$file] = $set
    }
    return $anchors[$file]
}

$files = @()
foreach ($p in $parts) {
    $dir = Join-Path $repo "$p\documentation"
    if (Test-Path -LiteralPath $dir) { $files += Get-ChildItem -LiteralPath $dir -Recurse -Filter '*.md' }
}
$files += Get-Item (Join-Path $repo 'CLAUDE.md'), (Join-Path $repo 'README.md')
$rules = Join-Path $repo '.claude\rules'
if (Test-Path -LiteralPath $rules) { $files += Get-ChildItem -LiteralPath $rules -Filter '*.md' }

$problems = [System.Collections.Generic.List[string]]::new()
$links = @{}   # file -> the files it links to
$count = 0
foreach ($file in $files) {
    $targets = [System.Collections.Generic.List[string]]::new()
    $links[$file.FullName] = $targets
    foreach ($line in (Get-Body $file.FullName)) {
        foreach ($m in [regex]::Matches($line, '\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)')) {
            $target = $m.Groups[1].Value
            if ($target -match '^(https?:|mailto:)') { continue }
            $count++
            $path, $fragment = ($target -split '#', 2)
            $resolved = if ($path) { [IO.Path]::GetFullPath((Join-Path $file.DirectoryName $path)) } else { $file.FullName }
            if (-not (Test-Path -LiteralPath $resolved)) {
                $problems.Add("$($file.FullName.Substring($repo.Length + 1)): broken link '$target'")
                continue
            }
            if ((Get-Item -LiteralPath $resolved).PSIsContainer) { continue }
            $targets.Add($resolved)
            if ($fragment -and $resolved -like '*.md' -and -not (Get-Anchors $resolved).Contains($fragment.ToLowerInvariant())) {
                $problems.Add("$($file.FullName.Substring($repo.Length + 1)): link '$target' names a heading that does not exist")
            }
        }
    }
}

# Completeness: every topic file of a part is reachable from its index.
foreach ($p in $parts) {
    $dir = Join-Path $repo "$p\documentation"
    $index = Join-Path $dir 'index.md'
    if (-not (Test-Path -LiteralPath $index)) { $problems.Add("$p/documentation/index.md is missing"); continue }
    $seen = [System.Collections.Generic.HashSet[string]]::new()
    $queue = [System.Collections.Generic.Queue[string]]::new()
    $queue.Enqueue((Get-Item -LiteralPath $index).FullName)
    while ($queue.Count) {
        $current = $queue.Dequeue()
        if (-not $seen.Add($current)) { continue }
        if ($links.ContainsKey($current)) { foreach ($t in $links[$current]) { if ($t -like '*.md') { $queue.Enqueue($t) } } }
    }
    foreach ($file in Get-ChildItem -LiteralPath $dir -Recurse -Filter '*.md') {
        if (-not $seen.Contains($file.FullName)) { $problems.Add("$p/documentation: '$($file.FullName.Substring($dir.Length + 1))' is not reachable from index.md") }
    }
}

if ($problems.Count) {
    $problems | ForEach-Object { Write-Host $_ }
    Write-Host "check-doc-links: $($problems.Count) problem(s) in $($files.Count) files ($count links)"
    exit 1
}
Write-Host "check-doc-links: OK ($($files.Count) files, $count relative links)"
exit 0
