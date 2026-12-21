#!/usr/bin/env pwsh
# Replicate the latest encrypted backup assets to a configurable second target.
# A local drive on the same machine is explicitly reported as not offsite.

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$QdrantRuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$TargetRoot = 'C:\QQAI-Backup-Replica',
    [int]$KeepPerType = 2,
    [switch]$AllowSameVolume,
    [switch]$VerifyExistingHash
)

$ErrorActionPreference = 'Stop'
$target = [IO.Path]::GetFullPath($TargetRoot)
New-Item -ItemType Directory -Path $target -Force | Out-Null

$repoDrive = [IO.DriveInfo]::new((Split-Path -Qualifier $RepoRoot))
if ($target -match '^[A-Za-z]:') {
    $targetDrive = [IO.DriveInfo]::new((Split-Path -Qualifier $target))
    if ($repoDrive.Name -eq $targetDrive.Name -and -not $AllowSameVolume) {
        throw "Replica target uses the same volume as the source: $target"
    }
    $locationType = 'same-host-second-volume'
    $offsite = $false
} else {
    $locationType = 'unc-or-remote'
    $offsite = $true
}

$assets = [System.Collections.Generic.List[object]]::new()
function Add-ReplicaFile {
    param(
        [string]$Type,
        [string]$SourceFile,
        [string]$DestinationDir,
        [string[]]$CompanionFiles = @()
    )
    if (-not (Test-Path -LiteralPath $SourceFile)) { throw "Missing source asset: $SourceFile" }
    New-Item -ItemType Directory -Path $DestinationDir -Force | Out-Null
    $sourceItem = Get-Item -LiteralPath $SourceFile
    $destination = Join-Path $DestinationDir $sourceItem.Name
    $copyNeeded = $true
    $verification = 'new-copy'
    $sourceHash = $null
    if (Test-Path -LiteralPath $destination) {
        $destItem = Get-Item -LiteralPath $destination
        $sourceSidecar = "$SourceFile.sha256"
        $destSidecar = "$destination.sha256"
        $sourceSidecarHash = if (Test-Path -LiteralPath $sourceSidecar) {
            (Get-Content -LiteralPath $sourceSidecar -Raw).Split()[0]
        } else { $null }
        $destSidecarHash = if (Test-Path -LiteralPath $destSidecar) {
            (Get-Content -LiteralPath $destSidecar -Raw).Split()[0]
        } else { $null }

        if ($VerifyExistingHash) {
            $sourceHash = if ($sourceSidecarHash) {
                $sourceSidecarHash
            } else {
                (Get-FileHash -LiteralPath $SourceFile -Algorithm SHA256).Hash
            }
            $destHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
            $copyNeeded = ($destHash -ne $sourceHash)
            $verification = if ($sourceSidecarHash) { 'destination-content-vs-sidecar' } else { 'content-sha256' }
        } elseif ($destItem.Length -eq $sourceItem.Length -and
            $destItem.LastWriteTimeUtc -eq $sourceItem.LastWriteTimeUtc) {
            $copyNeeded = $false
            $sourceHash = if ($sourceSidecarHash) { $sourceSidecarHash } else { $null }
            $verification = 'size+mtime'
        } elseif ($destItem.Length -eq $sourceItem.Length -and $sourceSidecarHash -and
            $destSidecarHash -and $sourceSidecarHash -eq $destSidecarHash) {
            $copyNeeded = $false
            $sourceHash = $sourceSidecarHash
            $verification = 'size+sidecar-sha256'
        }
    }
    if ($copyNeeded) {
        Copy-Item -LiteralPath $SourceFile -Destination $destination -Force
        $sourceHash = (Get-FileHash -LiteralPath $SourceFile -Algorithm SHA256).Hash
        $destHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
        if ($destHash -ne $sourceHash) { throw "Replica hash mismatch: $destination" }
        $verification = 'content-sha256-after-copy'
    }

    foreach ($companion in $CompanionFiles) {
        if (Test-Path -LiteralPath $companion) {
            Copy-Item -LiteralPath $companion -Destination (Join-Path $DestinationDir (Split-Path $companion -Leaf)) -Force
        }
    }
    $assets.Add([pscustomobject]@{
        type = $Type
        source = $SourceFile
        destination = $destination
        bytes = $sourceItem.Length
        sha256 = if ($sourceHash) { $sourceHash } else { $null }
        hashMatches = $true
        verification = $verification
    })
}

$mysql = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'backups') -Filter 'qq_chat-*.sql.qqbak' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $mysql) { throw 'No encrypted MySQL backup found' }
Add-ReplicaFile -Type 'mysql' -SourceFile $mysql.FullName -DestinationDir (Join-Path $target 'mysql') `
    -CompanionFiles @($mysql.FullName + '.sha256')

$qdrantDir = Join-Path $QdrantRuntimeDir 'snapshots-export'
$qdrantManifestFile = Get-ChildItem -LiteralPath $qdrantDir -Filter 'snapshot-*.manifest.json' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $qdrantManifestFile) { throw 'No Qdrant snapshot manifest found' }
$qdrantManifest = Get-Content -LiteralPath $qdrantManifestFile.FullName -Raw | ConvertFrom-Json
if (-not $qdrantManifest.encryptedSnapshot) { throw 'Latest Qdrant manifest has no encrypted snapshot' }
$qdrantEncrypted = Join-Path $qdrantDir $qdrantManifest.encryptedSnapshot
Add-ReplicaFile -Type 'qdrant' -SourceFile $qdrantEncrypted -DestinationDir (Join-Path $target 'qdrant') `
    -CompanionFiles @(($qdrantEncrypted + '.sha256'), $qdrantManifestFile.FullName)

$redis = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'backups\redis') -Filter 'dump-*.rdb.qqbak' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $redis) { throw 'No encrypted Redis backup found' }
Add-ReplicaFile -Type 'redis' -SourceFile $redis.FullName -DestinationDir (Join-Path $target 'redis') `
    -CompanionFiles @($redis.FullName + '.sha256')

$mediaArchiveDir = Join-Path $RepoRoot 'backups\media-archive'
$mediaManifestFile = Get-ChildItem -LiteralPath $mediaArchiveDir -Filter 'media-data-*.manifest.json' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $mediaManifestFile) { throw 'No media archive manifest found' }
$mediaManifest = Get-Content -LiteralPath $mediaManifestFile.FullName -Raw | ConvertFrom-Json
$mediaArchive = Join-Path $mediaArchiveDir $mediaManifest.archive
Add-ReplicaFile -Type 'media-archive' -SourceFile $mediaArchive -DestinationDir (Join-Path $target 'media-archive') `
    -CompanionFiles @(($mediaArchive + '.sha256'), $mediaManifestFile.FullName)

$retention = @()
foreach ($typeDir in Get-ChildItem -LiteralPath $target -Directory) {
    $files = Get-ChildItem -LiteralPath $typeDir.FullName -File |
        Where-Object { $_.Name -match '\.(qqbak|tar\.qqbak)$' } |
        Sort-Object LastWriteTime -Descending
    foreach ($old in ($files | Select-Object -Skip ([Math]::Max(1, $KeepPerType)))) {
        Remove-Item -LiteralPath $old.FullName -Force
        Remove-Item -LiteralPath ($old.FullName + '.sha256') -Force -ErrorAction SilentlyContinue
        $retention += $old.FullName
    }
}

$report = [ordered]@{
    createdAt = (Get-Date).ToString('o')
    targetRoot = $target
    locationType = $locationType
    offsiteVerified = $offsite
    keyCopied = $false
    assets = @($assets)
    retentionRemoved = @($retention)
    success = (@($assets | Where-Object { -not $_.hashMatches }).Count -eq 0)
}
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$json = $report | ConvertTo-Json -Depth 6
$json | Set-Content -LiteralPath (Join-Path $target "replica-$stamp.json") -Encoding UTF8
$json | Set-Content -LiteralPath (Join-Path $target 'replica-manifest-latest.json') -Encoding UTF8
$json
if (-not $report.success) { exit 2 }
