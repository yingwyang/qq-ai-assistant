#Requires -Version 7.2
[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path,
    [string]$EnvFile = '',
    [ValidateRange(14,365)][int]$RequiredDays = 14,
    [ValidatePattern('^[a-zA-Z0-9_-]+$')][string]$Collection = 'qqai_messages_v1_512_cosine',
    [switch]$Daily
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'P4Evidence.ps1')
$now = [datetimeoffset]::Now
try {
    $marker = (Get-Content -LiteralPath "$RuntimeDir/qdrant-cutover.marker" -Raw).Trim()
    if ($marker -notmatch '(Z|[+-]\d\d:\d\d)$') { throw 'Missing cutover timezone' }
    $cutover = [datetimeoffset]::Parse($marker)
    if ($cutover -gt $now) { throw 'Cutover marker is in the future' }
    $sample = & "$PSScriptRoot/stability-check.ps1" -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot `
        -EnvFile $EnvFile -Collection $Collection -DriftThreshold 0 -PassThru
    $now = [datetimeoffset]::Now
    $report = Get-P4Window "$RuntimeDir/stability" $cutover $now $RequiredDays $Collection
    $report.sampleHealthy = Test-P4Sample $sample $Collection
    if (!$report.sampleHealthy) {
        $report.blockers += @('Live stability probe failed') + @($sample.errors)
        $report.readyForP4 = $false
    }
    $report.dailyHealthy = $report.sampleHealthy -and !$report.invalidFiles.Count -and
        $report.unhealthyDays -notcontains $now.ToOffset($cutover.Offset).ToString('yyyy-MM-dd')
} catch {
    $report = [ordered]@{
        checkedAt = $now.ToString('o'); readyForP4 = $false; dailyHealthy = $false
        blockers = @("Readiness audit failed: $($_.Exception.Message)")
    }
}
$report.note = 'Read-only audit. Eligibility never authorizes an automatic production change.'
Write-P4Json $report "$RuntimeDir/p4-readiness-latest.json"
if ($Daily) {
    $dir = New-Item -ItemType Directory -Path "$RuntimeDir/p4-daily" -Force
    Write-P4Json $report (Join-Path $dir.FullName "readiness-$($now.ToString('yyyy-MM-dd')).json")
}
$report | ConvertTo-Json -Depth 8
if ($Daily) {
    if (!$report.dailyHealthy) { exit 1 }
} elseif (!$report.readyForP4) { exit 2 }
exit 0
