#Requires -Version 7.2
# Offline tests. Do not use the operational runtime, database or scheduled tasks.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'P4Evidence.ps1')
. (Join-Path $PSScriptRoot 'P4Artifact.ps1')
$root = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$name = 'qqai-evidence-test-' + [guid]::NewGuid().ToString('N')
$dir = New-Item -ItemType Directory -Path (Join-Path $root $name)
$now = [datetimeoffset]::Parse('2027-01-04T17:06:31+08:00')
$marker = $now.AddDays(-14)
$collection = 'fixture'
$script:passed = 0

function Assert-Check([bool]$Ok, [string]$Label) {
    if (!$Ok) { throw "FAIL $Label" }
    $script:passed++
    Write-Output "PASS $Label"
}
function Assert-Rejected([scriptblock]$Action, [string]$Label) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-Check $rejected $Label
}
function Add-Sample([int]$Days, [hashtable]$Overrides = @{}, [string]$Suffix = 'normal') {
    $time = $now.AddDays(-$Days)
    $sample = @{
        checkedAt = $time.ToUniversalTime().ToString('o'); healthy = $true; qdrantHealthy = $true
        mysqlCount = 42; qdrantCount = 42; drift = 0; syncBacklog = 0; syncFailed = 0
        staleEmbeddings = 0; errors = @(); latestSnapshot = 'fixture-export.snapshot'; snapshotAgeHours = 1
    }
    foreach ($key in $Overrides.Keys) { $sample[$key] = $Overrides[$key] }
    Write-P4Json $sample "$dir/stability-$($time.ToString('yyyy-MM-dd'))-$Suffix.json"
}
function Read-Window { Get-P4Window $dir.FullName $marker $now 14 $collection }

try {
    0..13 | ForEach-Object { Add-Sample $_ }
    $report = Read-Window
    Assert-Check ($report.readyForP4 -and $report.healthyEvidenceDays -eq 14) 'exact 14-day boundary'
    Assert-Check (!(Get-P4Window $dir.FullName $marker.AddSeconds(1) $now 14 $collection).readyForP4) 'one second early'
    Assert-Rejected { Get-P4Window $dir.FullName $marker $now 1 $collection } 'shortened observation window'
    Add-Sample 14
    Remove-Item -LiteralPath "$dir/stability-2026-12-29-normal.json"
    $report = Read-Window
    Assert-Check (!$report.readyForP4 -and $report.missingDays -contains '2026-12-29' -and
        $report.healthyEvidenceDays -eq 6) 'older day cannot fill internal gap'
    Add-Sample 6
    Add-Sample 6 @{healthy=$false; checkedAt=$now.AddDays(-6).AddHours(-1).ToString('o')} 'failed'
    Assert-Check (!(Read-Window).readyForP4) 'same-day successful retry cannot erase failure'
    Remove-Item -LiteralPath "$dir/stability-2026-12-29-failed.json"
    Add-Sample 0 @{checkedAt=$now.AddHours(-2).AddSeconds(-1).ToString('o')}
    Assert-Check (!(Read-Window).readyForP4) 'stale evidence based on exact timestamp'
    Add-Sample 0 @{checkedAt=$now.AddSeconds(1).ToString('o')}
    Assert-Check (!(Read-Window).readyForP4) 'future evidence'
    Add-Sample 0 @{checkedAt=$now.Date.AddMinutes(1).ToString('yyyy-MM-ddTHH:mm:ss') + '+08:00'}
    Assert-Check ((Read-Window).missingDays.Count -eq 0) 'marker offset controls daily boundaries'
    Add-Sample 0
    foreach ($field in 'drift','syncBacklog','syncFailed','staleEmbeddings','mysqlCount','qdrantCount') {
        Add-Sample 1 @{$field=1}
        Assert-Check (!(Read-Window).readyForP4) "reject $field mismatch even if flagged healthy"
    }
    Add-Sample 1 @{syncFailed=$null}
    Assert-Check (!(Read-Window).readyForP4) 'missing metrics'
    Add-Sample 1 @{healthy='false'}
    Assert-Check (!(Read-Window).readyForP4) 'non-boolean healthy'
    Add-Sample 1 @{latestSnapshot='other-export.snapshot'}
    Assert-Check (!(Read-Window).readyForP4) 'different collection'
    Add-Sample 1
    'broken' | Set-Content -LiteralPath "$dir/stability-2026-12-29-bad.json"
    Assert-Check (!(Read-Window).readyForP4) 'malformed in-window file'
    Remove-Item -LiteralPath "$dir/stability-2026-12-29-bad.json"
    Assert-Check ((Read-Window).readyForP4) 'valid window restored'

    $export = New-Item -ItemType Directory -Path "$dir/snapshots-export"
    $snap = 'fixture-one.snapshot'
    $path = Join-Path $export.FullName $snap
    $clock = [datetimeoffset]::Now
    'abc' | Set-Content -LiteralPath $path
    'xyz' | Set-Content -LiteralPath "$path.qqbak"
    (Get-Item $path).LastWriteTimeUtc = $clock.AddHours(-2).UtcDateTime
    $manifest = @{
        collection=$collection; snapshot=$snap; createdAt=$clock.AddHours(-2).ToString('o'); points=42
        encrypted=$true; encryptedSnapshot="$snap.qqbak"; encryptedBytes=(Get-Item "$path.qqbak").Length
        bytes=(Get-Item $path).Length; sha256=(Get-FileHash $path).Hash
        encryptedSha256=(Get-FileHash "$path.qqbak").Hash
    }
    $mp = "$export/snapshot-$snap.manifest.json"
    Assert-Rejected { Get-P4Snapshot $dir $collection $clock } 'missing manifest'
    Write-P4Json $manifest $mp
    Assert-Check ((Get-P4Snapshot $dir $collection $clock).points -eq 42) 'matching encrypted export'
    $clock.AddHours(-1).ToString('o') | Set-Content "$dir/snapshot-attempt-fixture.txt"
    Assert-Rejected { Get-P4Snapshot $dir $collection $clock } 'recent export cannot hide missed backup'
    Remove-Item -LiteralPath "$dir/snapshot-attempt-fixture.txt"
    Assert-Rejected { Get-P4Snapshot $dir $collection $clock.AddHours(35) } 'stale snapshot'
    'xyw' | Set-Content -LiteralPath "$path.qqbak"
    Assert-Rejected { Get-P4Snapshot $dir $collection $clock } 'same-size encrypted corruption'

    $src = New-Item -ItemType Directory -Path "$dir/backend/src/main/resources/db/migration" -Force
    $packed = New-Item -ItemType Directory -Path "$dir/jar/BOOT-INF/classes/db/migration" -Force
    1..9 | ForEach-Object { 'SELECT 1;' | Set-Content -LiteralPath "$src/V${_}__fixture.sql" }
    $sql = "$src/V10__retire_message_embedding_vector.sql"
    'ALTER TABLE message_embedding DROP COLUMN vector;' | Set-Content -LiteralPath $sql
    Copy-Item "$src/*.sql" -Destination $packed
    [IO.Compression.ZipFile]::CreateFromDirectory("$dir/jar", "$dir/candidate.jar")
    Assert-Check ((Test-P4Artifact $dir "$dir/candidate.jar").Length -eq 64) 'candidate contains expected migrations'
    'SELECT 2;' | Set-Content -LiteralPath "$src/V9__fixture.sql"
    Assert-Rejected { Test-P4Artifact $dir "$dir/candidate.jar" } 'stale packaged SQL'
    'SELECT 1;' | Set-Content -LiteralPath "$src/V9__fixture.sql"
    'ALTER TABLE messages DROP COLUMN id;' | Add-Content -LiteralPath $sql
    Assert-Rejected { Test-P4Artifact $dir "$dir/candidate.jar" } 'additional V10 operation'
    $hash = 'a' * 64
    $stats = @{rows=42; textChars=200; vectorColumns=1; flywayV10=0; metadataDigest=$hash; tableChecksum='123'}
    $drill = @{
        checkedAt=[datetimeoffset]::Now.ToString('o'); stage='complete'; success=$true; cleanup=$true
        backupVerified=$true; flywayValidated=$true; jarSha256=$hash
        before=$stats; after=$stats.Clone(); rollback=$stats.Clone()
    }
    $drill.after.vectorColumns = 0
    $drill.after.flywayV10 = 1
    Assert-P4Drill $drill $hash
    Assert-Rejected { Assert-P4Drill $drill ('b' * 64) } 'candidate rebuilt after rehearsal'
    $drill.rollback.tableChecksum = '321'
    Assert-Rejected { Assert-P4Drill $drill $hash } 'rollback contents differ'
    $drill.rollback.tableChecksum = '123'
    $drill.success = 'false'
    Assert-Rejected { Assert-P4Drill $drill $hash } 'invalid success flag'
    Write-Output "$script:passed P4 checks passed"
} finally {
    $resolved = (Get-Item -LiteralPath $dir.FullName).FullName
    if ($resolved -ne (Join-Path $root $name) -or $name -notmatch '^qqai-evidence-test-[0-9a-f]{32}$') {
        throw 'Unexpected fixture path'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
