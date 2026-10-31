<#
.SYNOPSIS
  Build, switch and run the BatchWise server from versioned copies, so rebuilding never touches a running server.

.DESCRIPTION
  The server never runs out of server\build\install. `build` runs installDist and copies the result to
  <home>\releases\<timestamp>-<git sha>, then points <home>\current.txt at it. `start`/`restart` run the
  release named in current.txt. Only the newest 3 releases are kept (the current and running ones are never deleted).

  Actions: build | start | stop | restart | status | releases | use <release> | prune
  Add -DryRun to any action to print what it would do without doing it.

.EXAMPLE
  .\scripts\batchwise-server.ps1 build
  .\scripts\batchwise-server.ps1 restart -DataDir C:\Users\you\BatchWise\server-test\data
#>
param(
    [Parameter(Position = 0)][ValidateSet('build', 'start', 'stop', 'restart', 'status', 'releases', 'use', 'prune')][string]$Action = 'status',
    [Parameter(Position = 1)][string]$Release,
    # Where releases, current.txt and server.pid live. Default: <repo>\server-run (git-ignored).
    [string]$ServerHome,
    # Becomes BATCHWISE_DATA_DIR. Default: the BATCHWISE_DATA_DIR already set, else <home>\data.
    [string]$DataDir,
    [int]$Keep = 3,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$InstallName = 'batchwise-server'

function Resolve-ServerHome([string]$Given, [string]$Repo) {
    if ($Given) { return $Given }
    if ($env:BATCHWISE_SERVER_HOME) { return $env:BATCHWISE_SERVER_HOME }
    return (Join-Path $Repo 'server-run')
}

function New-ReleaseName([datetime]$Now, [string]$Sha) {
    $stamp = $Now.ToString('yyyyMMdd-HHmmss')
    if ($Sha) { return "$stamp-$Sha" } else { return $stamp }
}

# Release folders are named so that sorting by name is sorting by age; newest first.
function Get-Releases([string]$Base) {
    $dir = Join-Path $Base 'releases'
    if (-not (Test-Path $dir)) { return @() }
    return @(Get-ChildItem $dir -Directory | Sort-Object Name -Descending | ForEach-Object { $_.Name })
}

function Get-ReleasesToDelete([string[]]$Names, [int]$KeepCount, [string[]]$Protected) {
    $keepSet = @($Names | Select-Object -First $KeepCount) + @($Protected | Where-Object { $_ })
    return @($Names | Where-Object { $_ -notin $keepSet })
}

function Get-Current([string]$Base) {
    $f = Join-Path $Base 'current.txt'
    if (Test-Path $f) { return (Get-Content $f -Raw).Trim() }
    return $null
}

# Server java processes whose command line points into $Dir (a run from that install folder).
function Get-ServerProcessesUsing([string]$Dir) {
    $needle = [System.IO.Path]::GetFullPath($Dir).TrimEnd('\')
    Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($needle, [StringComparison]::OrdinalIgnoreCase) -ge 0 }
}

function Get-RunningPid([string]$Base) {
    $f = Join-Path $Base 'server.pid'
    if (-not (Test-Path $f)) { return $null }
    $id = [int](Get-Content $f -Raw).Trim()
    if (Get-Process -Id $id -ErrorAction SilentlyContinue) { return $id }
    return $null
}

function Say([string]$Message) { Write-Host $Message }
function Do-Step([string]$Message, [scriptblock]$Block) {
    if ($script:DryRun) { Say "[dry run] $Message" } else { Say $Message; & $Block }
}

# The release folder a running server was started from, from its command line.
function Get-RunningRelease {
    foreach ($n in (Get-Releases $script:ServerHome)) {
        if (@(Get-ServerProcessesUsing (Join-Path $script:ServerHome "releases\$n")).Count -gt 0) { return $n }
    }
    return $null
}

function Invoke-Prune {
    $names = Get-Releases $script:ServerHome
    foreach ($n in (Get-ReleasesToDelete $names $script:Keep @((Get-Current $script:ServerHome), (Get-RunningRelease)))) {
        Do-Step "Deleting old release $n" { Remove-Item (Join-Path $script:ServerHome "releases\$n") -Recurse -Force }
    }
}

function Invoke-Build {
    $installDir = Join-Path $RepoRoot "server\build\install\$InstallName"
    $busy = @(Get-ServerProcessesUsing $installDir)
    if ($busy.Count -gt 0) {
        throw "A server is running from $installDir (pid $($busy[0].ProcessId)). Rebuilding there would break it. Stop it, then run it from a release with: .\scripts\batchwise-server.ps1 restart"
    }
    $sha = (& git -C $RepoRoot rev-parse --short HEAD 2>$null)
    $name = New-ReleaseName (Get-Date) $sha
    $target = Join-Path $script:ServerHome "releases\$name"
    Do-Step "Building: gradlew.bat :server:installDist" {
        Push-Location $RepoRoot
        try { & .\gradlew.bat :server:installDist; if ($LASTEXITCODE -ne 0) { throw "installDist failed (exit $LASTEXITCODE)" } } finally { Pop-Location }
    }
    Do-Step "Copying $installDir -> $target" {
        New-Item -ItemType Directory -Force (Split-Path $target) | Out-Null
        Copy-Item $installDir $target -Recurse
    }
    Do-Step "Pointing current at $name" { Set-Content (Join-Path $script:ServerHome 'current.txt') $name -Encoding ascii }
    Say "Release $name is ready. A running server is unchanged; run 'restart' to switch to it."
    Invoke-Prune
}

function Invoke-Stop {
    $id = Get-RunningPid $script:ServerHome
    if (-not $id) { Say 'No server running (per server.pid).'; return }
    Do-Step "Stopping server pid $id" {
        & taskkill.exe /PID $id /T /F | Out-Null
        Remove-Item (Join-Path $script:ServerHome 'server.pid') -ErrorAction SilentlyContinue
    }
}

function Invoke-Start {
    if ((Get-RunningPid $script:ServerHome) -and -not $script:DryRun) { throw "A server is already running (pid $(Get-RunningPid $script:ServerHome)). Use 'restart'." }
    $name = Get-Current $script:ServerHome
    if (-not $name) { $name = (Get-Releases $script:ServerHome | Select-Object -First 1) }
    if (-not $name) { throw "No release yet. Run: .\scripts\batchwise-server.ps1 build" }
    $bat = Join-Path $script:ServerHome "releases\$name\bin\$InstallName.bat"
    if (-not $script:DryRun -and -not (Test-Path $bat)) { throw "Release $name has no $bat" }
    $data = if ($script:DataDir) { $script:DataDir } elseif ($env:BATCHWISE_DATA_DIR) { $env:BATCHWISE_DATA_DIR } else { Join-Path $script:ServerHome 'data' }
    Do-Step "Starting release $name with BATCHWISE_DATA_DIR=$data : $bat serve" {
        New-Item -ItemType Directory -Force $data | Out-Null
        $env:BATCHWISE_DATA_DIR = $data
        $log = Join-Path $script:ServerHome 'server.log'
        $p = Start-Process -FilePath $bat -ArgumentList 'serve' -PassThru -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError (Join-Path $script:ServerHome 'server.err.log')
        Set-Content (Join-Path $script:ServerHome 'server.pid') $p.Id -Encoding ascii
        Say "Started pid $($p.Id); log: $log"
    }
}

function Invoke-Status {
    $cur = Get-Current $script:ServerHome
    $id = Get-RunningPid $script:ServerHome
    Say "Home:     $script:ServerHome"
    Say "Current:  $(if ($cur) { $cur } else { '(none)' })"
    Say "Running:  $(if ($id) { "pid $id, release $(Get-RunningRelease)" } else { 'no' })"
    Say "Releases: $((Get-Releases $script:ServerHome) -join ', ')"
}

if ($MyInvocation.InvocationName -eq '.') { return }   # dot-sourced by the tests: define the functions only

$script:ServerHome = Resolve-ServerHome $ServerHome $RepoRoot
switch ($Action) {
    'build'    { Invoke-Build }
    'start'    { Invoke-Start }
    'stop'     { Invoke-Stop }
    'restart'  { Invoke-Stop; Invoke-Start }
    'status'   { Invoke-Status }
    'releases' { Get-Releases $script:ServerHome }
    'use'      {
        if (-not $Release -or ($Release -notin (Get-Releases $script:ServerHome))) { throw "use <release>: one of $((Get-Releases $script:ServerHome) -join ', ')" }
        Do-Step "Pointing current at $Release" { Set-Content (Join-Path $script:ServerHome 'current.txt') $Release -Encoding ascii }
    }
    'prune'    { Invoke-Prune }
}
