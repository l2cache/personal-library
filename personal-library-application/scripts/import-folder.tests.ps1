#Requires -Version 7.0
<#
.SYNOPSIS
  Tests of import-folder.ps1 against an isolated e2e stack (stub model vendor) and temp folders.
.DESCRIPTION
  Pester 5 is not installed on the machine (Windows ships 3.4), so this is a self-contained script: every test is a
  scriptblock, failures are collected and the exit code is the number of failed tests. It never touches the real stack:
  without -BaseUrl it starts the compose project "pl-e2e-<Instance>" (as e2e.ps1 does) and removes it with its data
  directory at the end; with -BaseUrl it uses a stack you started, and refuses ports 8080 and 8081.
.PARAMETER Instance
  e2e instance name (default "imp").
.PARAMETER BaseUrl
  Use this running isolated stack instead of starting one.
.PARAMETER Keep
  Leave the stack running and the temp folders in place.
#>
[CmdletBinding()]
param([string]$Instance = 'imp', [string]$BaseUrl, [switch]$Keep)

$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$appDir = Split-Path -Parent $here
$import = Join-Path $here 'import-folder.ps1'
. (Join-Path $here 'common.ps1')

$tmpBase = if ($env:TEMP) { $env:TEMP } else { [IO.Path]::GetTempPath() }
$work = Join-Path $tmpBase "pl-import-tests-$([Guid]::NewGuid().ToString('N').Substring(0, 8))"
New-Item -ItemType Directory -Path $work | Out-Null

$stack = $null
$started = $false
if (-not $BaseUrl) {
    $stack = Resolve-E2eStack -AppDir $appDir -Instance $Instance
    $BaseUrl = "http://localhost:$($stack.Http)"
}
if ($BaseUrl -match ':(8080|8081)(/|$)') { throw "Refusing ${BaseUrl}: that is the real stack" }

$results = [Collections.Generic.List[object]]::new()

# ---------------------------------------------------------------- helpers

function New-TestPdf([string]$Path, [string]$Text = ([Guid]::NewGuid().ToString())) {
    # A one-page PDF with a correct xref table; the text makes every file distinct (the SHA-256 is the identity).
    $parent = Split-Path -Parent $Path
    if (-not (Test-Path $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
    $stream = "BT /F1 18 Tf 72 700 Td (Test book $Text) Tj ET"
    $objs = @(
        '<< /Type /Catalog /Pages 2 0 R >>',
        '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
        '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>',
        "<< /Length $($stream.Length) >>`nstream`n$stream`nendstream",
        '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>')
    $sb = [Text.StringBuilder]::new("%PDF-1.4`n")
    $offsets = @()
    for ($i = 0; $i -lt $objs.Count; $i++) {
        $offsets += $sb.Length
        [void]$sb.Append("$($i + 1) 0 obj`n$($objs[$i])`nendobj`n")
    }
    $xref = $sb.Length
    [void]$sb.Append("xref`n0 $($objs.Count + 1)`n0000000000 65535 f `n")
    foreach ($o in $offsets) { [void]$sb.Append(('{0:D10} 00000 n ' -f $o) + "`n") }
    [void]$sb.Append("trailer`n<< /Size $($objs.Count + 1) /Root 1 0 R >>`nstartxref`n$xref`n%%EOF`n")
    [IO.File]::WriteAllBytes($Path, [Text.Encoding]::ASCII.GetBytes($sb.ToString()))
}

function New-Root { $r = Join-Path $work ([Guid]::NewGuid().ToString('N').Substring(0, 6)); New-Item -ItemType Directory $r | Out-Null; $r }
function Uid { [Guid]::NewGuid().ToString('N').Substring(0, 8) }

function Invoke-Import {
    param([string]$Root, [hashtable]$Extra = @{}, [string]$Url = $BaseUrl)
    $params = @{ Root = $Root; BaseUrl = $Url; DelaySeconds = 0; RetryDelays = '0,0,0' } + $Extra
    $out = & pwsh -NoProfile -File $import @(foreach ($k in $params.Keys) { "-$k"; if ($params[$k] -isnot [bool]) { "$($params[$k])" } }) 2>&1 | ForEach-Object { "$_" }
    [pscustomobject]@{ Exit = $LASTEXITCODE; Out = ($out -join "`n") }
}

function Get-Records([string]$Root) {
    $p = Join-Path $Root 'manifest.jsonl'
    if (-not (Test-Path $p)) { return @() }
    $fs = [IO.FileStream]::new($p, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)   # shared: the import may be appending
    $reader = [IO.StreamReader]::new($fs); $all = $reader.ReadToEnd(); $reader.Dispose()
    @($all.Split("`n") | Where-Object { $_.Trim() } | ForEach-Object { try { $_ | ConvertFrom-Json } catch { } })
}
function Get-BookRecords([string]$Root) { @(Get-Records $Root | Where-Object type -eq 'book') }

function Get-Json([string]$Path) { Invoke-RestMethod -Uri "$BaseUrl$Path" -TimeoutSec 60 }
function Get-BookCount {
    $n = 0; $cursor = $null
    do {
        $page = Get-Json ("/api/books?limit=200" + $(if ($cursor) { "&cursor=$([uri]::EscapeDataString($cursor))" }))
        $n += @($page.items).Count; $cursor = $page.nextCursor
    } while ($cursor)
    $n
}
function Get-CollectionByName([string]$Name) { @((Get-Json '/api/collections?kind=MANUAL').items | Where-Object name -eq $Name)[0] }
function Get-CollectionBooks([string]$Id) { @((Get-Json "/api/collections/$Id/books?limit=200").items) }

function Assert([bool]$Condition, [string]$Message) { if (-not $Condition) { throw "Assertion failed: $Message" } }
function Assert-Equal($Expected, $Actual, [string]$What) { if ("$Expected" -ne "$Actual") { throw "$What : expected '$Expected' but was '$Actual'" } }

function Test([string]$Name, [scriptblock]$Body) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try { & $Body; $results.Add([pscustomobject]@{ Name = $Name; Ok = $true; Error = $null }); Write-Host ("  PASS {0} ({1:N0} s)" -f $Name, $sw.Elapsed.TotalSeconds) }
    catch { $results.Add([pscustomobject]@{ Name = $Name; Ok = $false; Error = "$($_.Exception.Message)" }); Write-Host "  FAIL $Name : $($_.Exception.Message)" }
}

function Start-FakeApi {
    # A minimal stand-in for the service, to make failures controllable: uploads whose body contains FAILME answer 500,
    # REJECTME answer 422 UPLOAD_TOO_MANY_PAGES, everything else is created. State.Uploads counts the upload calls.
    $probe = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0); $probe.Start(); $port = $probe.LocalEndpoint.Port; $probe.Stop()
    $listener = [Net.HttpListener]::new(); $listener.Prefixes.Add("http://127.0.0.1:$port/"); $listener.Start()
    $state = [hashtable]::Synchronized(@{ Uploads = 0; FailMarker = 'FAILME' })
    $ps = [powershell]::Create()
    [void]$ps.AddScript({
        param($listener, $state)
        while ($listener.IsListening) {
            try { $ctx = $listener.GetContext() } catch { break }
            $req = $ctx.Request; $res = $ctx.Response
            $status = 200; $body = '{}'; $type = 'application/json'
            $path = $req.Url.AbsolutePath
            $text = ''
            if ($req.HasEntityBody) { $text = [IO.StreamReader]::new($req.InputStream, [Text.Encoding]::Latin1).ReadToEnd() }
            if ($req.HttpMethod -eq 'GET' -and $path -eq '/api/collections') { $body = '{"items":[]}' }
            elseif ($req.HttpMethod -eq 'POST' -and $path -eq '/api/collections') { $status = 201; $body = '{"id":"' + [Guid]::NewGuid() + '"}' }
            elseif ($req.HttpMethod -eq 'POST' -and $path -eq '/api/books') {
                $state.Uploads++
                if ($text.Contains($state.FailMarker)) { $status = 500; $body = '{"code":"INTERNAL_SERVER_ERROR"}'; $type = 'application/problem+json' }
                elseif ($text.Contains('REJECTME')) { $status = 422; $body = '{"code":"UPLOAD_TOO_MANY_PAGES","detail":"too many pages"}'; $type = 'application/problem+json' }
                else { $status = 201; $body = '{"id":"' + [Guid]::NewGuid() + '"}' }
            }
            elseif ($req.HttpMethod -eq 'PUT') { $status = 204; $body = '' }
            $bytes = [Text.Encoding]::UTF8.GetBytes($body)
            $res.StatusCode = $status; $res.ContentType = $type; $res.ContentLength64 = $bytes.Length
            if ($bytes.Length) { $res.OutputStream.Write($bytes, 0, $bytes.Length) }
            $res.Close()
        }
    }).AddArgument($listener).AddArgument($state)
    [void]$ps.BeginInvoke()
    [pscustomobject]@{
        Url = "http://127.0.0.1:$port"; State = $state
        Stop = { try { $listener.Stop(); $listener.Close() } catch { }; try { $ps.Stop(); $ps.Dispose() } catch { } }.GetNewClosure()
    }
}

function Wait-Health([string]$Url, [int]$Seconds = 120) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        try { Invoke-RestMethod -Uri "$Url/api/collections" -TimeoutSec 5 | Out-Null; return } catch { Start-Sleep -Seconds 2 }
    }
    throw "stack at $Url did not answer"
}

# ---------------------------------------------------------------- stack

$savedEnv = @{}
foreach ($n in 'PL_E2E_HTTP_PORT', 'PL_E2E_POSTGRES_PORT', 'PL_E2E_DATA_DIR', 'PL_E2E_INSTANCE') { $savedEnv[$n] = [Environment]::GetEnvironmentVariable($n, 'Process') }
try {
    if ($stack) {
        Set-E2eEnvironment $stack
        Push-Location $appDir
        try {
            docker @($stack.Compose) down --volumes | Out-Null
            Assert-PortFree $stack.Http "UI of '$($stack.Project)'"
            Assert-PortFree $stack.Postgres "PostgreSQL of '$($stack.Project)'"
            if (Test-Path -LiteralPath $stack.DataDir) { Remove-Item -LiteralPath $stack.DataDir -Recurse -Force }
            docker @($stack.Compose) up -d --build --wait
            if ($LASTEXITCODE -ne 0) { throw 'docker compose up failed' }
            $started = $true
        }
        finally { Pop-Location }
    }
    Wait-Health $BaseUrl
    Write-Host "Stack $BaseUrl, temp $work"

    # ------------------------------------------------------------ tests

    Test 'collections only for directories with PDFs; nested, direct and mixed-case files; uploads, records, membership' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\PDF\one.pdf"
        New-TestPdf "$root\A-$u\two.PDF"
        New-TestPdf "$root\B-$u\epub\deep\three.pdf"
        New-Item -ItemType Directory "$root\C-$u" | Out-Null
        'x' | Set-Content "$root\C-$u\book.epub"; 'x' | Set-Content "$root\C-$u\book.zip"
        New-TestPdf "$root\root-level.pdf"
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert ($r.Out -match 'PDF\(s\) directly in the root') 'note about the root-level PDF'
        $books = Get-BookRecords $root
        Assert-Equal 3 $books.Count 'book records'
        Assert-Equal 3 @($books | Where-Object outcome -eq 'UPLOADED').Count 'UPLOADED'
        Assert (@($books | Where-Object { $_.path -eq "A-$u/PDF/one.pdf" }).Count -eq 1) 'relative path with forward slashes'
        Assert (@($books | Where-Object { -not $_.sha256 -or -not $_.bookId -or -not $_.collectionId -or -not $_.member }).Count -eq 0) 'record fields'
        Assert (@(Get-Records $root)[0].type -eq 'header' -and @(Get-Records $root)[0].version -eq 1) 'header first'
        Assert-Equal 2 @(Get-Records $root | Where-Object type -eq 'collection').Count 'collection records'
        $a = Get-CollectionByName "A-$u"; $b = Get-CollectionByName "B-$u"
        Assert ([bool]($a -and $b)) 'collections A and B exist'
        Assert (-not (Get-CollectionByName "C-$u")) 'no collection for the directory without PDFs'
        Assert-Equal 2 (Get-CollectionBooks $a.id).Count 'books in A'
        Assert-Equal 1 (Get-CollectionBooks $b.id).Count 'books in B'
        Assert (-not (Test-Path "$root\manifest.lock")) 'lock file removed'
    }

    Test 'a rerun uploads nothing; added directory and book upload only the new ones; deleted file is ignored' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\gone.pdf"
        Assert-Equal 0 (Invoke-Import $root).Exit 'first run'
        $before = Get-BookCount
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "rerun`n$($r.Out)"
        Assert ($r.Out -match 'UPLOADED 0, DUPLICATE 0') "rerun summary`n$($r.Out)"
        Assert-Equal 2 @(Get-BookRecords $root).Count 'no new records'
        Assert-Equal $before (Get-BookCount) 'library unchanged'
        New-TestPdf "$root\A-$u\new.pdf"; New-TestPdf "$root\D-$u\fresh.pdf"
        Remove-Item "$root\A-$u\gone.pdf"
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "after additions`n$($r.Out)"
        Assert-Equal 2 ([regex]::Matches($r.Out, '-> UPLOADED')).Count 'two uploads'
        Assert-Equal 4 @(Get-BookRecords $root).Count 'records'
        Assert-Equal ($before + 2) (Get-BookCount) 'two new books'
        Assert-Equal 3 (Get-CollectionBooks (Get-CollectionByName "A-$u").id).Count 'A keeps the removed file (no deletion tracking)'
        Assert ([bool](Get-CollectionByName "D-$u")) 'new directory has its collection'
    }

    Test 'interrupt after upload, before the record: rerun records DUPLICATE, adds membership, no second book' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\two.pdf"
        Assert-Equal 0 (Invoke-Import $root).Exit 'first run'
        $count = Get-BookCount
        $coll = (Get-CollectionByName "A-$u").id
        $lines = [IO.File]::ReadAllLines("$root\manifest.jsonl")
        $lastBook = $lines[-1] | ConvertFrom-Json
        [IO.File]::WriteAllLines("$root\manifest.jsonl", $lines[0..($lines.Count - 2)])      # the last record never made it
        Invoke-RestMethod -Method Delete -Uri "$BaseUrl/api/collections/$coll/books/$($lastBook.bookId)" | Out-Null   # nor the membership
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "rerun`n$($r.Out)"
        Assert ($r.Out -match [regex]::Escape($lastBook.path) + ' -> DUPLICATE ' + $lastBook.bookId) "DUPLICATE with the existing id`n$($r.Out)"
        Assert-Equal $count (Get-BookCount) 'no second book'
        Assert-Equal 2 (Get-CollectionBooks $coll).Count 'membership restored'
        Assert-Equal 'DUPLICATE' (@(Get-BookRecords $root | Where-Object path -eq $lastBook.path)[-1]).outcome 'recorded outcome'
    }

    Test 'a truncated last manifest line is tolerated and the next record starts on a new line' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\two.pdf"
        Assert-Equal 0 (Invoke-Import $root -Extra @{ MaxBooks = 1 }).Exit 'first run, one book'
        [IO.File]::AppendAllText("$root\manifest.jsonl", '{"type":"book","path":"A-' + $u + '/two.pdf","si')
        $count = Get-BookCount
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "rerun`n$($r.Out)"
        Assert ($r.Out -match '1 unreadable manifest line') "the broken line is reported`n$($r.Out)"
        Assert-Equal 2 @(Get-BookRecords $root).Count 'both books recorded'
        Assert-Equal ($count + 1) (Get-BookCount) 'second book uploaded once'
        $r = Invoke-Import $root
        Assert ($r.Out -match 'UPLOADED 0') 'third run is idle'
    }

    Test 'the same PDF in two directories: one book, two collections, one upload' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\same.pdf" "same-$u"
        Copy-Item "$root\A-$u\same.pdf" "$root\B-$u-copy.pdf" -ErrorAction SilentlyContinue
        New-Item -ItemType Directory "$root\B-$u" | Out-Null
        Move-Item "$root\B-$u-copy.pdf" "$root\B-$u\same-too.pdf"
        $count = Get-BookCount
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert-Equal ($count + 1) (Get-BookCount) 'one new book'
        $recs = Get-BookRecords $root
        Assert-Equal 'UPLOADED' $recs[0].outcome 'first'
        Assert-Equal 'DUPLICATE' $recs[1].outcome 'second'
        Assert-Equal $recs[0].bookId $recs[1].bookId 'same book id'
        Assert-Equal 1 (Get-CollectionBooks (Get-CollectionByName "A-$u").id).Count 'in A'
        Assert-Equal 1 (Get-CollectionBooks (Get-CollectionByName "B-$u").id).Count 'in B'
    }

    Test 'same file name, different content: two books (identity is the hash, not the name); the name is logged as different contents' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\book.pdf" "edition-one-$u"
        New-TestPdf "$root\B-$u\book.pdf" "edition-two-$u"
        $count = Get-BookCount
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert ($r.Out -match 'book\.pdf: 2 different contents') "duplicate-name log`n$($r.Out)"
        Assert-Equal ($count + 2) (Get-BookCount) 'two books'
        Assert-Equal 2 @(Get-BookRecords $root | Where-Object outcome -eq 'UPLOADED').Count 'both UPLOADED'
        Assert-Equal 1 (Get-CollectionBooks (Get-CollectionByName "A-$u").id).Count 'in A'
        Assert-Equal 1 (Get-CollectionBooks (Get-CollectionByName "B-$u").id).Count 'in B'
        $dry = Invoke-Import $root -Extra @{ DryRun = $true }
        Assert ($dry.Out -match 'book\.pdf: 2 different contents') 'dry run logs it too'
    }

    Test 'same content under different names and directories: one book in all collections, "same content as" logged' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\original.pdf" "same-$u"
        New-Item -ItemType Directory "$root\B-$u" | Out-Null
        Copy-Item "$root\A-$u\original.pdf" "$root\B-$u\renamed.pdf"
        New-Item -ItemType Directory "$root\C-$u" | Out-Null
        Copy-Item "$root\A-$u\original.pdf" "$root\C-$u\original.pdf"
        $count = Get-BookCount
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert-Equal ($count + 1) (Get-BookCount) 'one new book'
        $recs = Get-BookRecords $root
        Assert-Equal 'UPLOADED' $recs[0].outcome 'first'
        Assert-Equal 'DUPLICATE' $recs[1].outcome 'second'
        Assert-Equal 'DUPLICATE' $recs[2].outcome 'third'
        Assert-Equal $recs[0].bookId $recs[2].bookId 'same book id'
        Assert ($r.Out -match "renamed\.pdf -> DUPLICATE \S+ \(same content as A-$u/original\.pdf\)") "log line`n$($r.Out)"
        Assert ($r.Out -match 'original\.pdf: same content') "duplicate-name log`n$($r.Out)"
        foreach ($d in 'A', 'B', 'C') { Assert-Equal 1 (Get-CollectionBooks (Get-CollectionByName "$d-$u").id).Count "in $d" }
    }

    Test 'an oversize file is skipped before any upload, not recorded, and picked up when the limit allows it' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\big.pdf"
        $fake = Start-FakeApi
        try {
            $r = Invoke-Import $root -Url $fake.Url -Extra @{ MaxSizeBytes = 100 }
            Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
            Assert ($r.Out -match 'SKIPPED too large') "log line`n$($r.Out)"
            Assert-Equal 0 $fake.State.Uploads 'no upload call'
            Assert-Equal 0 @(Get-BookRecords $root).Count 'not recorded'
            $r = Invoke-Import $root -Url $fake.Url
            Assert-Equal 1 $fake.State.Uploads 'uploaded once the limit allows it'
            Assert-Equal 1 @(Get-BookRecords $root).Count 'recorded'
        }
        finally { & $fake.Stop }
    }

    Test 'server refusals (too many pages, not a PDF) are logged and skipped, not recorded, not counted as failures' {
        $root = New-Root; $u = Uid
        1..4 | ForEach-Object { New-TestPdf "$root\A-$u\r$_.pdf" "REJECTME-$_" }
        New-TestPdf "$root\A-$u\z-good.pdf"
        $fake = Start-FakeApi
        try {
            $r = Invoke-Import $root -Url $fake.Url
            Assert-Equal 0 $r.Exit "four refusals in a row do not stop the run`n$($r.Out)"
            Assert ($r.Out -match 'refused by the service \(UPLOAD_TOO_MANY_PAGES\)') "log`n$($r.Out)"
            Assert-Equal 1 @(Get-BookRecords $root).Count 'only the good book recorded'
            Assert ($r.Out -match 'Skipped \(not recorded') 'summary lists the skipped files'
        }
        finally { & $fake.Stop }
        $root2 = New-Root
        New-TestPdf "$root2\A-$u\good.pdf"
        'this is not a pdf' | Set-Content "$root2\A-$u\fake.pdf"
        $r = Invoke-Import $root2
        Assert ($r.Out -match 'fake\.pdf -> SKIPPED refused by the service \(UPLOAD_NOT_PDF\)') "real service: not a PDF is skipped`n$($r.Out)"
        Assert-Equal 0 $r.Exit 'exit'
        Assert-Equal 1 @(Get-BookRecords $root2).Count 'the fake is not recorded'
        $r = Invoke-Import $root2
        Assert ($r.Out -match 'fake\.pdf -> SKIPPED') 'checked again on the next run'
    }

    Test 'a failing book is retried 3 times, then skipped; the next books go on; the next run retries it' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\a1.pdf"; New-TestPdf "$root\A-$u\a2.pdf" "FAILME-$u"; New-TestPdf "$root\A-$u\a3.pdf"
        $fake = Start-FakeApi
        try {
            $r = Invoke-Import $root -Url $fake.Url
            Assert-Equal 0 $r.Exit "one failing book does not stop the run`n$($r.Out)"
            Assert ($r.Out -match 'retry 3 of 3') "three retries`n$($r.Out)"
            Assert-Equal 6 $fake.State.Uploads '1 + (1 + 3) + 1 upload calls'
            Assert-Equal 2 @(Get-BookRecords $root).Count 'the failing book is not recorded'
            Assert ($r.Out -match 'Failed \(not recorded; retried on the next run\)') 'summary lists it'
            $fake.State.FailMarker = 'NEVER'
            $r = Invoke-Import $root -Url $fake.Url
            Assert-Equal 3 @(Get-BookRecords $root).Count 'recorded after the service recovered'
        }
        finally { & $fake.Stop }
    }

    Test 'three different books failing in a row stop the run with exit code 1; a success resets the count' {
        $root = New-Root; $u = Uid
        1..5 | ForEach-Object { New-TestPdf "$root\A-$u\f$_.pdf" "FAILME-$_" }
        New-TestPdf "$root\A-$u\g.pdf"
        $fake = Start-FakeApi
        try {
            $r = Invoke-Import $root -Url $fake.Url
            Assert-Equal 1 $r.Exit "exit code`n$($r.Out)"
            Assert ($r.Out -match 'Stopping: 3 books failed in a row') "stop message`n$($r.Out)"
            Assert-Equal 12 $fake.State.Uploads '3 books x 4 attempts, then stop'
            Assert-Equal 0 @(Get-BookRecords $root).Count 'nothing recorded'
        }
        finally { & $fake.Stop }
        $root2 = New-Root
        New-TestPdf "$root2\A-$u\a1.pdf" "FAILME-1"; New-TestPdf "$root2\A-$u\a2.pdf" "FAILME-2"; New-TestPdf "$root2\A-$u\a3.pdf"
        New-TestPdf "$root2\A-$u\a4.pdf" "FAILME-4"; New-TestPdf "$root2\A-$u\a5.pdf" "FAILME-5"; New-TestPdf "$root2\A-$u\a6.pdf"
        $fake = Start-FakeApi
        try {
            $r = Invoke-Import $root2 -Url $fake.Url
            Assert-Equal 0 $r.Exit "two failures, a success, two failures: never three in a row`n$($r.Out)"
            Assert-Equal 2 @(Get-BookRecords $root2).Count 'the two good books recorded'
        }
        finally { & $fake.Stop }
    }

    Test '-DryRun writes nothing: no manifest, no collection, no upload' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"
        $count = Get-BookCount
        $r = Invoke-Import $root -Extra @{ DryRun = $true }
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert ($r.Out -match "Collection 'A-$u' would be created: 1 PDF") "plan printed`n$($r.Out)"
        Assert (-not (Test-Path "$root\manifest.jsonl")) 'no manifest'
        Assert (-not (Get-CollectionByName "A-$u")) 'no collection'
        Assert-Equal $count (Get-BookCount) 'no upload'
        # also works with no server at all
        $r = Invoke-Import $root -Extra @{ DryRun = $true } -Url 'http://127.0.0.1:1'
        Assert-Equal 0 $r.Exit 'dry run without a server'
    }

    Test '-MaxBooks stops after N uploads and the rerun continues' {
        $root = New-Root; $u = Uid
        1..3 | ForEach-Object { New-TestPdf "$root\A-$u\b$_.pdf" }
        $r = Invoke-Import $root -Extra @{ MaxBooks = 2 }
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert-Equal 2 @(Get-BookRecords $root).Count 'two uploaded'
        Assert ($r.Out -match 'remaining 1') "remaining count`n$($r.Out)"
        $r = Invoke-Import $root
        Assert-Equal 3 @(Get-BookRecords $root).Count 'third uploaded'
    }

    Test '-IndexingMode BATCH is accepted by the service and the book carries it' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\b.pdf"
        $r = Invoke-Import $root -Extra @{ IndexingMode = 'BATCH' }
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        $book = Get-Json "/api/books/$((Get-BookRecords $root)[0].bookId)"
        Assert-Equal 'BATCH' $book.indexingMode 'indexing mode'
    }

    Test 'a deleted collection is recreated only when new books arrive for it; pending membership is not forced into a recreated one' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\B-$u\one.pdf"
        Assert-Equal 0 (Invoke-Import $root).Exit 'first run'
        Invoke-RestMethod -Method Delete -Uri "$BaseUrl/api/collections/$((Get-CollectionByName "A-$u").id)" | Out-Null
        $r = Invoke-Import $root
        Assert (-not (Get-CollectionByName "A-$u")) "not recreated without new books`n$($r.Out)"
        New-TestPdf "$root\A-$u\two.pdf"
        $r = Invoke-Import $root
        $a = Get-CollectionByName "A-$u"
        Assert ([bool]$a) 'recreated for the new book'
        Assert-Equal 1 (Get-CollectionBooks $a.id).Count 'only the new book is in it'
    }

    Test 'a renamed collection is followed by its recorded id' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"
        Assert-Equal 0 (Invoke-Import $root).Exit 'first run'
        $a = Get-CollectionByName "A-$u"
        Invoke-RestMethod -Method Patch -Uri "$BaseUrl/api/collections/$($a.id)" -ContentType 'application/json' -Body (@{ name = "Renamed-$u" } | ConvertTo-Json) | Out-Null
        New-TestPdf "$root\A-$u\two.pdf"
        Assert-Equal 0 (Invoke-Import $root).Exit 'second run'
        Assert-Equal 2 (Get-CollectionBooks $a.id).Count 'new book went to the renamed collection'
        Assert (-not (Get-CollectionByName "A-$u")) 'no duplicate collection'
    }

    Test 'an existing collection with the same name (different case) is adopted, not duplicated' {
        $root = New-Root; $u = Uid
        $made = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/collections" -ContentType 'application/json' -Body (@{ name = "aDOPT-$u"; kind = 'MANUAL' } | ConvertTo-Json)
        New-TestPdf "$root\Adopt-$u\one.pdf"
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        Assert-Equal 1 (Get-CollectionBooks $made.id).Count 'adopted'
    }

    Test 'a directory name over 100 characters gives a truncated collection name; two such directories share it' {
        $root = New-Root
        $long = 'L' * 100
        New-TestPdf "$root\$long-first\one.pdf"; New-TestPdf "$root\$long-second\two.pdf"
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "exit`n$($r.Out)"
        $c = @((Get-Json '/api/collections?kind=MANUAL').items | Where-Object name -eq $long)
        Assert-Equal 1 $c.Count 'one collection named by the first 100 characters'
        Assert (@(Get-CollectionBooks $c[0].id).Count -ge 2) 'both books in it'
    }

    Test 'transient failure: an unreachable service records nothing and the run stops after 3 failures' {
        $root = New-Root; $u = Uid
        1..4 | ForEach-Object { New-TestPdf "$root\D$_-$u\b.pdf" }
        $r = Invoke-Import $root -Url 'http://127.0.0.1:1'
        Assert-Equal 1 $r.Exit "exit code`n$($r.Out)"
        Assert ($r.Out -match 'Stopping: 3 books failed in a row') "stop message`n$($r.Out)"
        Assert ($r.Out -match 'retry 3 of 3') "retried first`n$($r.Out)"
        Assert-Equal 0 @(Get-BookRecords $root).Count 'nothing recorded'
        $r = Invoke-Import $root
        Assert-Equal 0 $r.Exit "next run`n$($r.Out)"
        Assert-Equal 4 @(Get-BookRecords $root | Where-Object outcome -eq 'UPLOADED').Count 'retried and uploaded'
    }

    if ($stack) {
        Test 'transient failure mid-run: service stopped between books, not recorded, retried after the restart' {
            $root = New-Root; $u = Uid
            New-TestPdf "$root\A-$u\b1.pdf"
            Assert-Equal 0 (Invoke-Import $root).Exit 'first book'
            1..4 | ForEach-Object { New-TestPdf "$root\A-$u\c$_.pdf" }
            Push-Location $appDir
            try {
                docker @($stack.Compose) stop ui | Out-Null
                $r = Invoke-Import $root
                Assert-Equal 1 $r.Exit "exit with the stack down`n$($r.Out)"
                Assert-Equal 1 @(Get-BookRecords $root).Count 'nothing new recorded'
            }
            finally {
                docker @($stack.Compose) start ui | Out-Null
                Wait-Health $BaseUrl
                Pop-Location
            }
            $r = Invoke-Import $root
            Assert-Equal 0 $r.Exit "after restart`n$($r.Out)"
            Assert-Equal 5 @(Get-BookRecords $root | Where-Object outcome -eq 'UPLOADED').Count 'all uploaded'
        }
    }

    Test 'a reader holding the manifest open (not sharing writes) does not abort a running import: the append retries' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\two.pdf"
        $p = Start-Process pwsh -ArgumentList @('-NoProfile', '-File', $import, '-Root', $root, '-BaseUrl', $BaseUrl, '-DelaySeconds', '2') -PassThru -WindowStyle Hidden
        try {
            $deadline = [DateTime]::UtcNow.AddSeconds(120)
            while (@(Get-BookRecords $root).Count -lt 1 -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
            $holder = [IO.FileStream]::new("$root\manifest.jsonl", [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
            Start-Sleep -Seconds 5      # the second upload and its append fall into this window
            $holder.Dispose()
            Assert ($p.WaitForExit(120000)) 'the run finished'
            Assert-Equal 0 $p.ExitCode 'exit code'
            Assert-Equal 2 @(Get-BookRecords $root).Count 'both books recorded'
        }
        finally { if (-not $p.HasExited) { $p.Kill($true) } }
        $dry = Invoke-Import $root -Extra @{ DryRun = $true }
        Assert-Equal 0 $dry.Exit "dry run while nothing runs`n$($dry.Out)"
    }

    Test 'a relative -Root works; a dry run does not take the lock; a lock error is reported as it is' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"
        Push-Location (Split-Path -Parent $root)
        try {
            $out = & pwsh -NoProfile -File $import -Root (Split-Path -Leaf $root) -BaseUrl $BaseUrl -DryRun 2>&1 | ForEach-Object { "$_" }
            Assert ($LASTEXITCODE -eq 0 -and ($out -join "`n") -match [regex]::Escape($root)) "relative root resolved against the current directory`n$($out -join "`n")"
        }
        finally { Pop-Location }
        $holder = [IO.FileStream]::new("$root\manifest.lock", [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        try {
            $dry = Invoke-Import $root -Extra @{ DryRun = $true }
            Assert-Equal 0 $dry.Exit "dry run ignores the lock`n$($dry.Out)"
            $r = Invoke-Import $root
            Assert-Equal 2 $r.Exit 'exit'
            Assert ($r.Out -match 'Another import') "sharing violation named as such`n$($r.Out)"
        }
        finally { $holder.Dispose() }
        Remove-Item "$root\manifest.lock" -ErrorAction SilentlyContinue
    }

    Test 'a second concurrent run on the same root is refused' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\two.pdf"
        $first = Start-Process pwsh -ArgumentList @('-NoProfile', '-File', $import, '-Root', $root, '-BaseUrl', $BaseUrl, '-DelaySeconds', '20') -PassThru -WindowStyle Hidden
        try {
            $deadline = [DateTime]::UtcNow.AddSeconds(90)
            while (-not (Test-Path "$root\manifest.lock") -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 300 }
            $r = Invoke-Import $root
            Assert-Equal 2 $r.Exit "exit of the second run`n$($r.Out)"
            Assert ($r.Out -match 'Another import') 'message'
        }
        finally { if (-not $first.HasExited) { $first.Kill($true) } }
    }

    Test 'Ctrl+C-like kill during the delay leaves a readable manifest; rerun completes without duplicates' {
        $root = New-Root; $u = Uid
        New-TestPdf "$root\A-$u\one.pdf"; New-TestPdf "$root\A-$u\two.pdf"
        $count = Get-BookCount
        $p = Start-Process pwsh -ArgumentList @('-NoProfile', '-File', $import, '-Root', $root, '-BaseUrl', $BaseUrl, '-DelaySeconds', '60') -PassThru -WindowStyle Hidden
        $deadline = [DateTime]::UtcNow.AddSeconds(120)
        while (@(Get-BookRecords $root).Count -lt 1 -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 300 }
        $p.Kill($true); $p.WaitForExit()
        Assert-Equal 1 @(Get-BookRecords $root).Count 'one record before the kill'
        Assert-Equal 0 (Invoke-Import $root).Exit 'rerun'
        Assert-Equal 2 @(Get-BookRecords $root).Count 'both recorded'
        Assert-Equal ($count + 2) (Get-BookCount) 'two books'
    }
}
finally {
    foreach ($n in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($n, $savedEnv[$n], 'Process') }
    if ($stack -and -not $Keep) {
        Push-Location $appDir
        try { Set-E2eEnvironment $stack; docker @($stack.Compose) down --volumes | Out-Null }
        finally { Pop-Location }
        $inst = Split-Path -Parent $stack.DataDir
        if ((Split-Path -Leaf (Split-Path -Parent $inst)) -eq 'e2e-instances' -and (Test-Path $inst)) { Remove-Item -LiteralPath $inst -Recurse -Force }
    }
    if (-not $Keep -and (Test-Path $work)) { Remove-Item -LiteralPath $work -Recurse -Force }
}

$failed = @($results | Where-Object { -not $_.Ok })
Write-Host ''
Write-Host ("import-folder tests: {0} passed, {1} failed" -f ($results.Count - $failed.Count), $failed.Count)
foreach ($f in $failed) { Write-Host "  FAILED: $($f.Name)`n    $($f.Error)" }
exit $failed.Count
