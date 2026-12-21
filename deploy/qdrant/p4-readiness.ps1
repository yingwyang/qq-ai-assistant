[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [int]$RequiredDays = 14,
    [int]$DriftThreshold = 200
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (-not $EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
$markerPath = Join-Path $RuntimeDir 'qdrant-cutover.marker'
if (-not (Test-Path -LiteralPath $markerPath)) {
    throw "Cutover marker missing: $markerPath"
}
$cutover = [datetimeoffset]::Parse((Get-Content -LiteralPath $markerPath -Raw).Trim())
$now = [datetimeoffset]::Now
$elapsedDays = [Math]::Floor(($now - $cutover).TotalDays)

& (Join-Path $PSScriptRoot 'stability-check.ps1') -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot `
    -EnvFile $EnvFile -DriftThreshold $DriftThreshold | Out-Null
$stabilityExit = $LASTEXITCODE

$evidenceDir = Join-Path $RuntimeDir 'stability'
$records = @()
if (Test-Path -LiteralPath $evidenceDir) {
    foreach ($file in Get-ChildItem -LiteralPath $evidenceDir -Filter 'stability-*.json' -File) {
        try { $records += Get-Content -LiteralPath $file.FullName -Raw | ConvertFrom-Json } catch { }
    }
}
$records = @($records | Where-Object { $_.checkedAt -and [datetimeoffset]::Parse($_.checkedAt) -ge $cutover })
$healthyDates = @($records | Where-Object { $_.healthy } |
    ForEach-Object { ([datetimeoffset]::Parse($_.checkedAt)).ToString('yyyy-MM-dd') } |
    Sort-Object -Unique)
$latest = $records | Sort-Object { [datetimeoffset]::Parse($_.checkedAt) } -Descending | Select-Object -First 1
$latestAgeHours = if ($latest) {
    [Math]::Round(($now - [datetimeoffset]::Parse($latest.checkedAt)).TotalHours, 2)
} else { $null }

$snapshot = Get-ChildItem -LiteralPath (Join-Path $RuntimeDir 'snapshots-export') -Filter '*.snapshot' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$snapshotAgeHours = if ($snapshot) { [Math]::Round(($now.LocalDateTime - $snapshot.LastWriteTime).TotalHours, 2) } else { $null }

$blockers = [System.Collections.Generic.List[string]]::new()
if ($elapsedDays -lt $RequiredDays) { $blockers.Add("Elapsed days $elapsedDays < $RequiredDays") }
if ($healthyDates.Count -lt $RequiredDays) { $blockers.Add("Healthy evidence days $($healthyDates.Count) < $RequiredDays") }
if ($stabilityExit -ne 0) { $blockers.Add('Latest stability check failed') }
if (-not $latest) { $blockers.Add('No stability evidence found') }
elseif ($latestAgeHours -gt 2) { $blockers.Add("Latest stability evidence is stale: $latestAgeHours hours") }
if (-not $snapshot) { $blockers.Add('No exported snapshot found') }
elseif ($snapshotAgeHours -gt 36) { $blockers.Add("Latest snapshot is stale: $snapshotAgeHours hours") }
if ($latest -and $latest.syncFailed -gt 0) { $blockers.Add("Outbox failed tasks: $($latest.syncFailed)") }
if ($latest -and $latest.staleEmbeddings -gt 0) { $blockers.Add("Stale MySQL embeddings: $($latest.staleEmbeddings)") }

$report = [ordered]@{
    checkedAt = $now.ToString('o')
    cutoverAt = $cutover.ToString('o')
    earliestEligibleDate = $cutover.AddDays($RequiredDays).ToString('o')
    elapsedDays = $elapsedDays
    requiredDays = $RequiredDays
    healthyEvidenceDays = $healthyDates.Count
    latestEvidenceAt = if ($latest) { $latest.checkedAt } else { $null }
    latestEvidenceAgeHours = $latestAgeHours
    latestSnapshot = if ($snapshot) { $snapshot.Name } else { $null }
    latestSnapshotAgeHours = $snapshotAgeHours
    readyForP4 = $blockers.Count -eq 0
    blockers = @($blockers)
    note = 'Read-only readiness audit. This script never drops or modifies the MySQL vector column.'
}

$reportPath = Join-Path $RuntimeDir 'p4-readiness-latest.json'
$report | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $reportPath -Encoding UTF8
$report | ConvertTo-Json -Depth 5
if (-not $report.readyForP4) { exit 2 }
