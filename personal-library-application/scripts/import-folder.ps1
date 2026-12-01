#Requires -Version 7.0
<#
.SYNOPSIS
  Imports the PDFs of a folder tree into the library, one at a time, and groups them in one manual collection per
  top-level directory. Safe to interrupt (Ctrl+C) and to run again.
.DESCRIPTION
  1. Scans -Root: every top-level directory whose tree holds at least one PDF (any depth, case-insensitive ".pdf")
     becomes a MANUAL collection named like the directory (cut to 100 characters, see NOTES). Other files are ignored,
     PDFs directly in -Root belong to no directory and are ignored with a note.
  2. Uploads the PDFs that the manifest does not list as done, one by one: upload, record, sleep -DelaySeconds, next.
  Directories are visited alphabetically, files by relative path, so a rerun is deterministic.

  Every uploaded book starts indexing and model calls (identification, indexing): this costs money. Start with
  -DryRun.
.PARAMETER Root
  The folder to import (for example D:\library\HumbleBundleIT). The manifest "manifest.jsonl" lives in it.
.PARAMETER BaseUrl
  The UI proxy, which also serves /api (the service port itself is not published). Default http://localhost:8080.
.PARAMETER DelaySeconds
  Pause after each new upload (not after a duplicate or a skipped file). Default 60; 0 for tests.
.PARAMETER IndexingMode
  SYNC or BATCH, sent in the "metadata" part of every upload. Without it the service decides.
.PARAMETER DryRun
  Prints what would be created and uploaded. Writes nothing: no manifest, no collection, no upload.
.PARAMETER MaxBooks
  Stops after this many new uploads (outcome UPLOADED).
.PARAMETER UploadTimeoutSeconds
  Longest time for one upload request. Default 900.
.PARAMETER MaxSizeBytes
  Files larger than this are skipped without uploading (logged, not recorded, checked again on every run). Default
  209715200, the service limit `personal-library.upload.max-bytes` (200 MiB, inclusive).
.PARAMETER RetryDelays
  Seconds to wait before each retry of a transient failure (no answer, timeout, 5xx, 429, 408, 401/403). Default
  "10,30,60": three retries. A book that still fails is skipped (not recorded) and retried on the next run.
.PARAMETER MaxConsecutiveFailures
  The run stops (exit code 1) after this many different books failed in a row, each after its retries. A success resets
  the count; skipped files do not count. Default 3.
.NOTES
  Manifest "<Root>\manifest.jsonl": append-only JSON Lines, see documentation/operations/folder-import.md.
  A collection name longer than 100 characters is cut to its first 100 UTF-16 characters, then trailing whitespace is
  removed; two directories that end up with the same (folded) name share one collection.
  Identity is by SHA-256, never by file name: a file whose content is already in the manifest is not uploaded, its book is
  added to the directory's collection and the path is recorded as DUPLICATE. File names that occur in several places are
  listed at the start, in -DryRun and in the summary, with the verdict "same content" or "different contents".
  Outcomes in the manifest: UPLOADED and DUPLICATE only. Skipped files (too large, refused by the service) and failures are
  never recorded.
  Exit code: 0 when the run reached its end or stopped by -MaxBooks; 1 when it stopped on errors; 2 for invalid input or a
  second run on the same root.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Root,
    [string]$BaseUrl = 'http://localhost:8080',
    [ValidateRange(0, 86400)][int]$DelaySeconds = 60,
    [ValidateSet('SYNC', 'BATCH')][string]$IndexingMode,
    [switch]$DryRun,
    [ValidateRange(1, 1000000)][int]$MaxBooks,
    [ValidateRange(1, 86400)][int]$UploadTimeoutSeconds = 900,
    [ValidateRange(1, [long]::MaxValue)][long]$MaxSizeBytes = 209715200,
    [ValidatePattern('^\d+(,\d+)*$')][string]$RetryDelays = '10,30,60',
    [ValidateRange(1, 1000)][int]$MaxConsecutiveFailures = 3
)

$ErrorActionPreference = 'Stop'
$script:ManifestVersion = 1
$RetryDelayList = @($RetryDelays.Split(',') | ForEach-Object { [int]$_ })
$RejectCodes = @('UPLOAD_NOT_PDF', 'UPLOAD_TOO_LARGE', 'UPLOAD_TOO_MANY_PAGES', 'UPLOAD_ENCRYPTED')

if (-not (Test-Path -LiteralPath $Root -PathType Container)) {
    Write-Error "Root '$Root' is not a directory" -ErrorAction Continue
    exit 2
}
$rootFull = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Root).TrimEnd('\', '/')
try { [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false) } catch { }   # non-ASCII file names print correctly
$manifestPath = Join-Path $rootFull 'manifest.jsonl'
$script:Base = $BaseUrl.TrimEnd('/')

# ---------------------------------------------------------------- helpers

function Get-Now { [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ss.fffZ') }

function Get-NameKey([string]$Name) {
    # The server's comparison key (TextFolding.key): NFKC, lower case, accents of Latin/Greek/Cyrillic letters removed.
    $text = ($Name -replace '\s+', ' ').Trim().Normalize([Text.NormalizationForm]::FormKC).Normalize([Text.NormalizationForm]::FormD)
    $sb = [Text.StringBuilder]::new()
    $foldMarks = $false
    foreach ($rune in $text.EnumerateRunes()) {
        $cp = $rune.Value
        $cat = [Globalization.CharUnicodeInfo]::GetUnicodeCategory($cp)
        if ($cat -in 'NonSpacingMark', 'SpacingCombiningMark', 'EnclosingMark') {
            if (-not $foldMarks) { [void]$sb.Append($rune.ToString()) }
            continue
        }
        $foldMarks = ($cp -le 0x24F) -or ($cp -ge 0x1E00 -and $cp -le 0x1EFF) -or ($cp -ge 0x370 -and $cp -le 0x3FF) -or
            ($cp -ge 0x1F00 -and $cp -le 0x1FFF) -or ($cp -ge 0x400 -and $cp -le 0x52F)
        [void]$sb.Append($rune.ToString())
    }
    return $sb.ToString().Normalize([Text.NormalizationForm]::FormC).ToLowerInvariant() -replace '\s+', ' '
}

function Get-CollectionName([string]$Dir) {
    $name = ($Dir -replace '\s+', ' ').Trim().Normalize([Text.NormalizationForm]::FormC)
    if ($name.Length -gt 100) {
        $name = $name.Substring(0, 100)
        if ([char]::IsHighSurrogate($name[$name.Length - 1])) { $name = $name.Substring(0, 99) }
        $name = $name.TrimEnd()
    }
    return $name
}

function Format-Size([long]$Bytes) {
    if ($Bytes -ge 1GB) { return '{0:N1} GiB' -f ($Bytes / 1GB) }
    if ($Bytes -ge 1MB) { return '{0:N1} MiB' -f ($Bytes / 1MB) }
    return '{0:N0} KiB' -f ($Bytes / 1KB)
}

# ---------------------------------------------------------------- HTTP

$script:Http = [Net.Http.HttpClient]::new()
$script:Http.Timeout = [Threading.Timeout]::InfiniteTimeSpan   # every call has its own cancellation token
$script:Http.DefaultRequestHeaders.Add('Accept', 'application/json, application/problem+json')

function Invoke-Api {
    # Returns Status (0 = no answer: network, timeout), Json (parsed body or $null), Code (problem "code"), Error.
    # The wait loop polls so that Ctrl+C is honoured within a quarter of a second, and the finally block cancels the
    # request in flight.
    param([string]$Method, [string]$Path, [scriptblock]$NewContent, [int]$TimeoutSeconds = 60)
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), $script:Base + $Path)
    $cts = [Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds($TimeoutSeconds))
    $result = [pscustomobject]@{ Status = 0; Json = $null; Code = $null; Error = $null }
    try {
        if ($NewContent) { $request.Content = & $NewContent }
        $task = $script:Http.SendAsync($request, [Net.Http.HttpCompletionOption]::ResponseContentRead, $cts.Token)
        while (-not $task.Wait(250)) { }
        $response = $task.Result
        $result.Status = [int]$response.StatusCode
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if ($body) {
            try { $result.Json = $body | ConvertFrom-Json -ErrorAction Stop } catch { $result.Json = $null }
        }
        if ($result.Json -and $result.Json.PSObject.Properties['code']) { $result.Code = [string]$result.Json.code }
        if ($result.Status -ge 400) { $result.Error = "HTTP $($result.Status)$(if ($result.Code) { " $($result.Code)" })$(if ($result.Json -and $result.Json.PSObject.Properties['detail']) { ": $($result.Json.detail)" })" }
    }
    catch [System.Management.Automation.PipelineStoppedException] { throw }
    catch {
        $inner = $_.Exception
        while ($inner.InnerException) { $inner = $inner.InnerException }
        $result.Error = if ($inner -is [OperationCanceledException]) { "timeout after $TimeoutSeconds s" } else { $inner.Message }
    }
    finally {
        $cts.Cancel()
        $cts.Dispose()
        $request.Dispose()   # also disposes the multipart content and its file stream
    }
    return $result
}

function Test-Transient($Result) {
    return $Result.Status -eq 0 -or $Result.Status -ge 500 -or $Result.Status -in 401, 403, 408, 429
}

function Invoke-ApiRetry {
    # Invoke-Api with retries for transient answers (no answer, 5xx, 429, 408, 401/403), waiting $RetryDelayList seconds
    # before each retry. $NewContent is a factory, so every attempt gets a fresh body (and file stream).
    param([string]$Method, [string]$Path, [scriptblock]$NewContent, [int]$TimeoutSeconds = 60)
    $attempt = 0
    while ($true) {
        $r = Invoke-Api $Method $Path $NewContent $TimeoutSeconds
        if (-not (Test-Transient $r) -or $attempt -ge $RetryDelayList.Count) { return $r }
        $wait = $RetryDelayList[$attempt]
        $attempt++
        Write-Host "  $($r.Error); retry $attempt of $($RetryDelayList.Count) in $wait s"
        if ($wait -gt 0) { Start-Sleep -Seconds $wait }
    }
}

# ---------------------------------------------------------------- manifest

$script:Done = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::OrdinalIgnoreCase)
$script:CollectionRecords = @{}       # top-level directory -> last recorded collection id
$script:ShaToBook = @{}               # sha256 -> id of a book this manifest knows
$script:ShaToPath = @{}               # sha256 -> the path it was first recorded for
$script:HashByPath = [Collections.Generic.Dictionary[string, string]]::new([StringComparer]::OrdinalIgnoreCase)
$script:PendingMembers = [Collections.Generic.List[object]]::new()
$script:BrokenLines = 0

function Read-Manifest {
    if (-not (Test-Path -LiteralPath $manifestPath)) { return }
    $members = [ordered]@{}
    # Shared read: a concurrent reader (editor, antivirus, a dry run) must not block, nor be blocked by, our appends.
    $reader = [IO.StreamReader]::new([IO.FileStream]::new($manifestPath, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite), [Text.Encoding]::UTF8)
    try { $lines = @(while ($null -ne ($l = $reader.ReadLine())) { $l }) } finally { $reader.Dispose() }
    foreach ($line in $lines) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        try { $rec = $line | ConvertFrom-Json -ErrorAction Stop }
        catch { $script:BrokenLines++; continue }       # a truncated line (an interrupted write) is ignored
        switch ($rec.type) {
            'collection' { if ($rec.dir -and $rec.collectionId) { $script:CollectionRecords[[string]$rec.dir] = [string]$rec.collectionId } }
            'book' {
                if ($rec.outcome -in 'UPLOADED', 'DUPLICATE' -and $rec.path) {
                    $script:Done[[string]$rec.path] = $rec
                    if ($rec.sha256) { $script:HashByPath[[string]$rec.path] = [string]$rec.sha256 }
                    if ($rec.sha256 -and $rec.bookId -and -not $script:ShaToBook.ContainsKey([string]$rec.sha256)) {
                        $script:ShaToBook[[string]$rec.sha256] = [string]$rec.bookId
                        $script:ShaToPath[[string]$rec.sha256] = [string]$rec.path
                    }
                    if ($rec.bookId -and $rec.collectionId -and $rec.member -eq $false) {
                        $members["$($rec.path)|$($rec.collectionId)"] = $rec
                    }
                }
            }
            'membership' { $members.Remove("$($rec.path)|$($rec.collectionId)") }
        }
    }
    foreach ($rec in $members.Values) { $script:PendingMembers.Add($rec) }
}

function Add-ManifestRecord([System.Collections.IDictionary]$Record) {
    # One line, appended and flushed to disk before returning; an interrupt can only truncate the line being written.
    $json = ($Record | ConvertTo-Json -Compress -Depth 4)
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes($json + "`n")
    # Another process may hold the file open for a moment (a reader that does not share writes): a short bounded retry.
    $stream = $null
    for ($try = 1; $try -le 50; $try++) {
        try { $stream = [IO.FileStream]::new($manifestPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::ReadWrite); break }
        catch {
            $io = $_.Exception
            while ($io.InnerException -and $io -isnot [IO.IOException]) { $io = $io.InnerException }   # the constructor call wraps it
            if ($io -isnot [IO.IOException] -or $try -eq 50) { throw }
            Start-Sleep -Milliseconds 200
        }
    }
    try {
        [void]$stream.Seek(0, [IO.SeekOrigin]::End)
        if ($stream.Length -eq 0) {
            $header = [Text.UTF8Encoding]::new($false).GetBytes((([ordered]@{ type = 'header'; version = $script:ManifestVersion; at = (Get-Now) } | ConvertTo-Json -Compress) + "`n"))
            $stream.Write($header, 0, $header.Length)
        }
        else {
            $stream.Seek(-1, [IO.SeekOrigin]::End) | Out-Null
            if ($stream.ReadByte() -ne 10) { $stream.WriteByte(10) }   # a truncated last line: finish it so ours starts on a new line
        }
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
    }
    finally { $stream.Dispose() }
}

# ---------------------------------------------------------------- scan

function Get-Plan {
    $dirs = [IO.Directory]::GetDirectories($rootFull) | ForEach-Object { [IO.Path]::GetFileName($_) } |
        Sort-Object -Property @{ Expression = { $_.ToUpperInvariant() } }
    $plan = [Collections.Generic.List[object]]::new()
    foreach ($dir in $dirs) {
        $dirFull = Join-Path $rootFull $dir
        $files = foreach ($f in [IO.Directory]::EnumerateFiles($dirFull, '*', [IO.SearchOption]::AllDirectories)) {
            if ([IO.Path]::GetExtension($f) -ieq '.pdf') {
                [pscustomobject]@{ Dir = $dir; Full = $f; Rel = ($f.Substring($rootFull.Length + 1) -replace '\\', '/') }
            }
        }
        $files = @($files | Sort-Object -Property @{ Expression = { $_.Rel.ToUpperInvariant() } })
        if ($files.Count -gt 0) { $plan.Add([pscustomobject]@{ Dir = $dir; Files = $files }) }
    }
    return $plan
}

# ---------------------------------------------------------------- collections

$script:ServerById = $null
$script:ServerByKey = $null
$script:CollectionCache = @{}

function Update-ServerCollections {
    $r = Invoke-ApiRetry GET '/api/collections?kind=MANUAL'
    if ($r.Status -ne 200 -or -not $r.Json) { throw [InvalidOperationException]::new("listing collections failed: $($r.Error)") }
    $script:ServerById = @{}
    $script:ServerByKey = @{}
    foreach ($c in @($r.Json.items)) {
        if ($c.kind -and $c.kind -ne 'MANUAL') { continue }
        $script:ServerById[[string]$c.id] = $c
        $script:ServerByKey[(Get-NameKey ([string]$c.name))] = [string]$c.id
    }
}

function Find-Collection([string]$Dir) {
    $recorded = $script:CollectionRecords[$Dir]
    if ($recorded -and $script:ServerById.ContainsKey($recorded)) { return $recorded }   # follows a rename by the owner
    $key = Get-NameKey (Get-CollectionName $Dir)
    if ($script:ServerByKey.ContainsKey($key)) { return $script:ServerByKey[$key] }
    return $null
}

function Resolve-Collection([string]$Dir, [bool]$Create) {
    # The id of the collection of a top-level directory: the recorded one while it exists, else the one with the same
    # (folded) name, else (only with $Create) a new one. Returns '' when it does not exist and may not be created.
    # Throws InvalidOperationException for a failed call; the caller counts that as a failure.
    if ($script:CollectionCache.ContainsKey($Dir)) { return $script:CollectionCache[$Dir] }
    if (-not $script:ServerById) { Update-ServerCollections }
    $id = Find-Collection $Dir
    if (-not $id) {
        if (-not $Create) { return '' }
        $name = Get-CollectionName $Dir
        $body = @{ name = $name; kind = 'MANUAL' } | ConvertTo-Json -Compress
        $r = Invoke-ApiRetry POST '/api/collections' { [Net.Http.StringContent]::new($body, [Text.Encoding]::UTF8, 'application/json') }
        if ($r.Status -in 200, 201 -and $r.Json.id) { $id = [string]$r.Json.id; $script:ServerById[$id] = $r.Json; $script:ServerByKey[(Get-NameKey $name)] = $id }
        elseif ($r.Code -eq 'COLLECTION_EXISTS') {
            Update-ServerCollections
            $id = Find-Collection $Dir
            if (-not $id) { throw [InvalidOperationException]::new("collection '$name' exists but cannot be found by name") }
        }
        else { throw [InvalidOperationException]::new("creating collection '$name' failed: $($r.Error)") }
        Write-Host "Collection '$name' created ($id)"
    }
    if ($script:CollectionRecords[$Dir] -ne $id) {
        Add-ManifestRecord ([ordered]@{ type = 'collection'; dir = $Dir; collectionId = $id; at = (Get-Now) })
        $script:CollectionRecords[$Dir] = $id
    }
    $script:CollectionCache[$Dir] = $id
    return $id
}

function Add-ToCollection([string]$CollectionId, [string]$BookId) {
    # Idempotent PUT. Returns the result object of Invoke-Api.
    return Invoke-ApiRetry PUT "/api/collections/$CollectionId/books/$BookId"
}

# ---------------------------------------------------------------- upload

function Send-Pdf([string]$Path) {
    $name = [IO.Path]::GetFileName($Path)
    $content = {
        $multipart = [Net.Http.MultipartFormDataContent]::new()
        $stream = [IO.FileStream]::new($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read, 81920, [IO.FileOptions]::SequentialScan)
        $file = [Net.Http.StreamContent]::new($stream)      # streamed from disk, never read into memory
        $file.Headers.ContentType = [Net.Http.Headers.MediaTypeHeaderValue]::new('application/pdf')
        $multipart.Add($file, 'file', $name)
        if ($IndexingMode) {
            $meta = [Net.Http.StringContent]::new((@{ indexingMode = $IndexingMode } | ConvertTo-Json -Compress), [Text.Encoding]::UTF8, 'application/json')
            $multipart.Add($meta, 'metadata')
        }
        , $multipart    # the comma: a multipart content is enumerable and PowerShell would unroll it into its parts
    }.GetNewClosure()
    return Invoke-ApiRetry POST '/api/books' $content $UploadTimeoutSeconds
}


# ---------------------------------------------------------------- identity by content

function Get-Sha([object]$Item) {
    # SHA-256 of a file; the manifest's value for a file that is done, computed (and remembered) otherwise.
    if (-not $script:HashByPath.ContainsKey($Item.Rel)) {
        $script:HashByPath[$Item.Rel] = (Get-FileHash -Algorithm SHA256 -LiteralPath $Item.Full).Hash.ToLowerInvariant()
    }
    return $script:HashByPath[$Item.Rel]
}

function Show-DuplicateNames([object[]]$Items) {
    # File names that occur in more than one place, with the verdict by content: the same name says nothing about the
    # book (another bundle may hold another edition); only the hash decides.
    $groups = @($Items | Group-Object -Property { [IO.Path]::GetFileName($_.Rel).ToUpperInvariant() } | Where-Object Count -gt 1 |
        Sort-Object -Property Name)
    if ($groups.Count -eq 0) { Write-Host 'No file name occurs in more than one place.'; return }
    Write-Host "File names in more than one place ($($groups.Count)); the hash decides what is the same book:"
    foreach ($g in $groups) {
        $members = @($g.Group | Sort-Object -Property { $_.Rel.ToUpperInvariant() })
        $hashes = @($members | ForEach-Object { Get-Sha $_ })
        $distinct = @($hashes | Select-Object -Unique).Count
        $verdict = if ($distinct -eq 1) { 'same content' } else { "$distinct different contents" }
        Write-Host ("  {0}: {1}" -f [IO.Path]::GetFileName($members[0].Rel), $verdict)
        for ($i = 0; $i -lt $members.Count; $i++) { Write-Host ("    {0}  [{1}]" -f $members[$i].Rel, $hashes[$i].Substring(0, 8)) }
    }
}

# ---------------------------------------------------------------- main

# One real run at a time per root: the lock is taken before the manifest is read. A dry run reads with sharing and takes no lock.
$lock = $null
if (-not $DryRun) {
    try {
        $lock = [IO.FileStream]::new((Join-Path $rootFull 'manifest.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None, 1, [IO.FileOptions]::DeleteOnClose)
    }
    catch {
        $io = $_.Exception
        while ($io.InnerException -and $io -isnot [IO.IOException]) { $io = $io.InnerException }   # the constructor call wraps it
        $sharing = ($io -is [IO.IOException]) -and (($io.HResult -band 0xFFFF) -in 32, 33)
        $why = if ($sharing) { "Another import of '$rootFull' is running (manifest.lock is held)." } else { "Cannot take '$rootFull\manifest.lock': $($_.Exception.Message)" }
        Write-Error $why -ErrorAction Continue
        exit 2
    }
}
else { $RetryDelayList = @() }   # a dry run fails fast when the stack is down instead of waiting through the retries

Read-Manifest
$plan = Get-Plan
$allItems = @($plan | ForEach-Object { $_.Files })
$pending = @($allItems | Where-Object { -not $script:Done.ContainsKey($_.Rel) })
$rootPdfs = @([IO.Directory]::EnumerateFiles($rootFull, '*.pdf')).Count

Write-Host "Root $rootFull"
Write-Host ("{0} top-level directories with PDFs, {1} PDFs, {2} done in the manifest, {3} to upload ({4})" -f
    $plan.Count, $allItems.Count, ($allItems.Count - $pending.Count), $pending.Count, (Format-Size (($pending | ForEach-Object { (Get-Item -LiteralPath $_.Full).Length } | Measure-Object -Sum).Sum)))
if ($rootPdfs -gt 0) { Write-Host "Note: $rootPdfs PDF(s) directly in the root belong to no directory and are ignored." }
if ($script:BrokenLines -gt 0) { Write-Host "Note: $($script:BrokenLines) unreadable manifest line(s) ignored (an interrupted write)." }
Show-DuplicateNames $allItems

if ($DryRun) {
    Write-Host 'DRY RUN: nothing is created, uploaded or written.'
    $listed = $true
    try { Update-ServerCollections } catch { $listed = $false; Write-Host "Cannot list the collections ($($_.Exception.Message)); assuming none exist." }
    foreach ($entry in $plan) {
        $name = Get-CollectionName $entry.Dir
        $existing = if ($listed) { Find-Collection $entry.Dir } else { $null }
        $todo = @($entry.Files | Where-Object { -not $script:Done.ContainsKey($_.Rel) })
        $state = if ($existing) { 'exists' } elseif ($script:CollectionRecords.ContainsKey($entry.Dir)) { 'was deleted; recreated only because there are new books' } else { 'would be created' }
        if (-not $existing -and $script:CollectionRecords.ContainsKey($entry.Dir) -and $todo.Count -eq 0) { $state = 'gone, nothing new to upload: not recreated' }
        Write-Host ("Collection '{0}' {1}: {2} PDF(s), {3} to upload" -f $name, $state, $entry.Files.Count, $todo.Count)
    }
    $i = 0
    $wouldUpload = 0
    $seen = @{}
    foreach ($item in $pending) {
        $i++
        $size = (Get-Item -LiteralPath $item.Full).Length
        $note = ''
        if ($size -gt $MaxSizeBytes) { $note = ' [too large: would be skipped]' }
        else {
            $sha = Get-Sha $item
            if ($script:ShaToPath.ContainsKey($sha)) { $note = " [same content as $($script:ShaToPath[$sha]): no upload, membership only]" }
            elseif ($seen.ContainsKey($sha)) { $note = " [same content as $($seen[$sha]): no upload, membership only]" }
            else { $seen[$sha] = $item.Rel; $wouldUpload++ }
        }
        Write-Host ("[{0}/{1}] {2} ({3}){4}" -f $i, $pending.Count, $item.Rel, (Format-Size $size), $note)
    }
    Write-Host ("Would upload {0} PDF(s), with {1} s between uploads." -f $wouldUpload, $DelaySeconds)
    exit 0
}


$counts = [ordered]@{ UPLOADED = 0; DUPLICATE = 0 }
$skipped = [Collections.Generic.List[string]]::new()
$failedBooks = [Collections.Generic.List[string]]::new()
$failures = 0           # books that failed in a row (after their retries); a success resets it
$stopReason = $null
$exitCode = 0
$processed = 0
$total = $pending.Count
# The progress label counts over every PDF in the tree, so a rerun continues the numbering: files done in earlier runs
# come first.
$doneBefore = $allItems.Count - $pending.Count

function Register-Failure([string]$What, [string]$Book) {
    $script:failures++
    if ($Book) { $script:failedBooks.Add("${Book}: $What") }
    Write-Host "  FAILED, not recorded, retried on the next run: $What ($($script:failures) in a row)"
    if ($script:failures -ge $MaxConsecutiveFailures) {
        $script:stopReason = "Stopping: $($script:failures) books failed in a row. Last: $What. Check the stack at $($script:Base) and run again; nothing failed was recorded, so it will be retried."
    }
}

try {
    # Memberships that failed after an upload in an earlier run.
    $skippedMembers = 0
    foreach ($rec in @($script:PendingMembers)) {
        if ($stopReason) { break }
        $dir = ([string]$rec.path).Split('/')[0]
        try { $cid = Resolve-Collection $dir $false } catch { Register-Failure $_.Exception.Message $rec.path; continue }
        if (-not $cid) { $skippedMembers++; continue }   # the owner deleted the collection: not recreated for an old book
        $r = Add-ToCollection $cid ([string]$rec.bookId)
        if ($r.Status -in 200, 201, 204) {
            Add-ManifestRecord ([ordered]@{ type = 'membership'; path = $rec.path; collectionId = $cid; bookId = $rec.bookId; at = (Get-Now) })
            Write-Host "Membership added: $($rec.path)"
            $failures = 0
        }
        elseif ($r.Code -in 'BOOK_NOT_FOUND', 'COLLECTION_NOT_FOUND') { $skippedMembers++ }
        elseif ($r.Code -eq 'BOOK_NOT_CATALOGUED') { Write-Host "  not catalogued yet, retried on the next run: $($rec.path)" }
        else { Register-Failure "membership: $($r.Error)" $rec.path }
    }
    if ($skippedMembers -gt 0) { Write-Host "Note: $skippedMembers pending membership(s) skipped (book or collection deleted)." }

    # Collections of directories that the manifest does not know yet are created now (new directories).
    if (-not $stopReason) {
        foreach ($entry in $plan) {
            if ($script:CollectionRecords.ContainsKey($entry.Dir)) { continue }
            try { [void](Resolve-Collection $entry.Dir $true) } catch { Register-Failure $_.Exception.Message $null; if ($stopReason) { break } }
        }
    }

    foreach ($item in $pending) {
        if ($stopReason) { break }
        if ($PSBoundParameters.ContainsKey('MaxBooks') -and $counts.UPLOADED -ge $MaxBooks) { $stopReason = "Stopping: -MaxBooks $MaxBooks uploads reached."; break }
        $processed++
        $label = "[$($doneBefore + $processed)/$($allItems.Count)] $($item.Rel)"
        $size = (Get-Item -LiteralPath $item.Full).Length

        if ($size -gt $MaxSizeBytes) {
            # Would be rejected by the service: not sent, not recorded (checked again on every run).
            $skipped.Add("$($item.Rel): too large ($(Format-Size $size), limit $(Format-Size $MaxSizeBytes))")
            Write-Host "$label -> SKIPPED too large ($(Format-Size $size) > $(Format-Size $MaxSizeBytes))"
            continue
        }

        $record = [ordered]@{ type = 'book'; path = $item.Rel; size = $size; sha256 = (Get-Sha $item); outcome = $null; bookId = $null; collectionId = $null; member = $false; at = $null }
        try { $cid = Resolve-Collection $item.Dir $true } catch { Write-Host $label; Register-Failure $_.Exception.Message $item.Rel; continue }
        $record.collectionId = $cid

        $bookId = $null
        $outcome = $null
        $put = $null
        $note = ''
        if ($script:ShaToBook.ContainsKey($record.sha256)) {
            # The same content is already in the library (another path): no upload, only the membership.
            $known = $script:ShaToBook[$record.sha256]
            $put = Add-ToCollection $cid $known
            if ($put.Code -eq 'BOOK_NOT_FOUND') { $script:ShaToBook.Remove($record.sha256); $script:ShaToPath.Remove($record.sha256); $put = $null }   # deleted by the owner: upload again
            else { $bookId = $known; $outcome = 'DUPLICATE'; $note = " (same content as $($script:ShaToPath[$record.sha256]))" }
        }

        if (-not $outcome) {
            $up = Send-Pdf $item.Full
            if ($up.Status -in 200, 201 -and $up.Json.id) { $outcome = 'UPLOADED'; $bookId = [string]$up.Json.id }
            elseif ($up.Status -eq 409 -and $up.Code -eq 'UPLOAD_DUPLICATE' -and $up.Json.existingBookId) { $outcome = 'DUPLICATE'; $bookId = [string]$up.Json.existingBookId; $note = ' (already in the library)' }
            elseif ($up.Code -in $RejectCodes -or $up.Status -eq 413) {
                $code = if ($up.Code) { $up.Code } else { 'UPLOAD_TOO_LARGE' }
                $skipped.Add("$($item.Rel): refused by the service ($code)")
                Write-Host "$label -> SKIPPED refused by the service ($code), not recorded"
                continue
            }
            elseif ($up.Status -eq 400) {
                Write-Host $label
                $stopReason = "Stopping: the service refuses the request itself ($($up.Error)). Nothing recorded."
                $exitCode = 1; break
            }
            else { Write-Host $label; Register-Failure "upload: $($up.Error)" $item.Rel; continue }
            $put = Add-ToCollection $cid $bookId
        }

        $record.outcome = $outcome; $record.bookId = $bookId; $record.at = Get-Now
        $record.member = $put.Status -in 200, 201, 204
        Add-ManifestRecord $record
        if (-not $script:ShaToBook.ContainsKey($record.sha256)) { $script:ShaToBook[$record.sha256] = $bookId; $script:ShaToPath[$record.sha256] = $item.Rel }
        $counts[$outcome]++
        if (-not $record.member) { $note += " (membership pending: $($put.Error))" }
        Write-Host "$label -> $outcome $bookId$note"
        if (-not $record.member -and $put.Code -ne 'BOOK_NOT_CATALOGUED') { Register-Failure "membership: $($put.Error)" $item.Rel } else { $failures = 0 }

        if ($outcome -eq 'UPLOADED' -and $DelaySeconds -gt 0 -and -not $stopReason) {
            $more = $processed -lt $total -and -not ($PSBoundParameters.ContainsKey('MaxBooks') -and $counts.UPLOADED -ge $MaxBooks)
            if ($more) { Start-Sleep -Seconds $DelaySeconds }
        }
    }
}
finally {
    $lock.Dispose()
    $script:Http.Dispose()
}

if ($stopReason -and $stopReason -notlike '*-MaxBooks*') { $exitCode = 1 }
Write-Host ''
if ($stopReason) { Write-Host $stopReason }
Write-Host ("Summary: UPLOADED {0}, DUPLICATE {1}, skipped {2}, failed (not recorded) {3}, remaining {4}" -f
    $counts.UPLOADED, $counts.DUPLICATE, $skipped.Count, $failedBooks.Count, ($total - ($counts.UPLOADED + $counts.DUPLICATE)))
if ($skipped.Count -gt 0) {
    Write-Host 'Skipped (not recorded; checked again on the next run):'
    $skipped | ForEach-Object { Write-Host "  $_" }
}
if ($failedBooks.Count -gt 0) {
    Write-Host 'Failed (not recorded; retried on the next run):'
    $failedBooks | ForEach-Object { Write-Host "  $_" }
}
Show-DuplicateNames $allItems
exit $exitCode
