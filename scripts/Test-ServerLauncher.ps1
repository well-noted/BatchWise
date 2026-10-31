# Checks the launcher's release naming and pruning logic. Run: powershell -File scripts\Test-ServerLauncher.ps1
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'batchwise-server.ps1')
function Check($cond, $msg) { if (-not $cond) { throw "FAIL: $msg" } else { Write-Host "ok: $msg" } }

Check ((New-ReleaseName ([datetime]'2026-10-30 14:05:09') 'abc1234') -eq '20261030-140509-abc1234') 'release name'
Check ((Resolve-ServerHome 'X:\h' 'R') -eq 'X:\h') 'explicit home wins'

$names = '20261030-5', '20261029-4', '20261028-3', '20261027-2', '20261026-1'
Check (((Get-ReleasesToDelete $names 3 @()) -join ',') -eq '20261027-2,20261026-1') 'keeps newest 3'
Check (((Get-ReleasesToDelete $names 3 @('20261026-1')) -join ',') -eq '20261027-2') 'never deletes a protected (current/running) release'

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("bwl-" + [guid]::NewGuid())
foreach ($n in $names) { New-Item -ItemType Directory -Force (Join-Path $tmp "releases\$n") | Out-Null }
Check ((Get-Releases $tmp)[0] -eq '20261030-5') 'releases listed newest first'
Set-Content (Join-Path $tmp 'current.txt') '20261029-4'
Check ((Get-Current $tmp) -eq '20261029-4') 'current marker read'
Remove-Item $tmp -Recurse -Force

# A dry run of the real script must not create anything.
$home2 = Join-Path ([IO.Path]::GetTempPath()) ("bwl-" + [guid]::NewGuid())
& (Join-Path $PSScriptRoot 'batchwise-server.ps1') build -ServerHome $home2 -DryRun | Out-Host
Check (-not (Test-Path $home2)) 'dry-run build changes nothing'
Write-Host 'All launcher checks passed.'
