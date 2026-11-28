#Requires -Version 7.0
# Shared helpers, dot-sourced by the other scripts. Never prints variable values.

# Names of the variables that may live at Windows user scope (a shell started before they were added lacks them).
$script:UserScopeVariables = @(
    'PL_ANTHROPIC_API_KEY', 'PL_OPENAI_API_KEY', 'PL_VOYAGE_API_KEY', 'PL_TYPESAFE_API_KEY'
)

function Import-UserScopeVariables {
    foreach ($name in $script:UserScopeVariables) {
        if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) {
            $value = [Environment]::GetEnvironmentVariable($name, 'User')
            if (-not [string]::IsNullOrEmpty($value)) {
                [Environment]::SetEnvironmentVariable($name, $value, 'Process')
                Write-Host "Loaded $name from the user-scope environment"
            }
        }
    }
}

function Get-GitBranch {
    # The current branch name ("HEAD" when detached, empty outside a git checkout).
    param([string]$Directory)
    $branch = git -C $Directory rev-parse --abbrev-ref HEAD 2>$null
    if ($LASTEXITCODE -ne 0) { return '' }
    return "$branch".Trim()
}

function Assert-RealStackAllowed {
    # The real stack (project "personal-library", the owner's data directory) belongs to master: a worktree would
    # replace the owner's containers and could migrate the real database with unmerged migrations.
    param([string]$Directory, [switch]$AllowNonMaster)
    $branch = Get-GitBranch $Directory
    if ($branch -ne 'master' -and -not $AllowNonMaster) {
        throw "Refusing to touch the real stack from branch '$branch': only 'master' may. " +
            "Use .\scripts\e2e.ps1 -Instance <name> -KeepRunning for a dev stack, or pass -AllowNonMaster " +
            "together with a non-real PL_DATA_DIR."
    }
    if ($branch -ne 'master') {
        # -AllowNonMaster is for a stack on a different data directory, never for the owner's database.
        $configured = if ($env:PL_DATA_DIR) { $env:PL_DATA_DIR } else { Join-Path $Directory '..\..\personal-library-data' }
        $resolved = [IO.Path]::GetFullPath($configured, $Directory).TrimEnd('\', '/')
        $real = [IO.Path]::GetFullPath((Get-DataRoot $Directory)).TrimEnd('\', '/')
        if ($resolved -ieq $real) {
            throw "Refusing to use the real data directory '$real' from branch '$branch', even with -AllowNonMaster: " +
                "set PL_DATA_DIR to another directory first."
        }
    }
}

function Assert-PortFree {
    # Fails with a clear message when something already listens on the local TCP port.
    param([string]$Port, [string]$What)
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Parse('127.0.0.1'), [int]$Port)
    try {
        $listener.Start()
    }
    catch {
        throw "Port $Port ($What) is already in use. Another e2e instance may map to the same port slot " +
            "(different names can share one): pass -HttpPort and -PostgresPort, or stop whatever holds the port."
    }
    finally {
        $listener.Stop()
    }
}

function Get-DataRoot {
    # The personal-library-data directory next to the MAIN checkout, the same for every worktree.
    param([string]$Directory)
    $common = git -C $Directory rev-parse --path-format=absolute --git-common-dir 2>$null
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($common)) {
        # Not a git checkout: fall back to the layout of the repository (data directory next to the checkout).
        return [IO.Path]::GetFullPath((Join-Path $Directory '..\..\personal-library-data'))
    }
    $mainCheckout = Split-Path -Parent ([IO.Path]::GetFullPath("$common".Trim()))
    return Join-Path (Split-Path -Parent $mainCheckout) 'personal-library-data'
}

function Get-InstancePorts {
    # Ports of an e2e instance. "step-NN" and "step-NNb" use 18100 + code / 55500 + code with code = NN * 10 (+ 5 for
    # a "b" step), so parallel steps never collide. Any other name gets a stable slot in 18400.. / 55800.. derived
    # from the name; two names that hash to the same slot must pass explicit ports.
    param([string]$Instance)
    if ($Instance -match '^step-(\d+)(b?)$') {
        $code = [int]$Matches[1] * 10 + $(if ($Matches[2]) { 5 } else { 0 })
        return @{ Http = 18100 + $code; Postgres = 55500 + $code }
    }
    $hash = 0
    foreach ($c in $Instance.ToCharArray()) { $hash = ($hash * 31 + [int]$c) % 100 }
    return @{ Http = 18400 + $hash; Postgres = 55800 + $hash }
}
