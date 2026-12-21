#!/usr/bin/env pwsh
# Create an encrypted tar archive from the media/config mirror. The daily mirror remains available for fast restore.

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$MediaDir,
    [string]$DataDir,
    [string]$ArchiveDir,
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [int]$Keep = 2,
    [double]$MinimumFreeGb = 5
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force
if (-not (Test-Path -LiteralPath $BackupKeyFile)) { throw "Backup encryption key not found: $BackupKeyFile" }
if (-not $MediaDir) { $MediaDir = Join-Path $RepoRoot 'backups\media' }
if (-not $DataDir) { $DataDir = Join-Path $RepoRoot 'backups\data' }
if (-not $ArchiveDir) { $ArchiveDir = Join-Path $RepoRoot 'backups\media-archive' }
if (-not (Test-Path -LiteralPath $MediaDir)) { throw "Media mirror not found: $MediaDir" }
if (-not (Test-Path -LiteralPath $DataDir)) { throw "Data mirror not found: $DataDir" }
New-Item -ItemType Directory -Path $ArchiveDir -Force | Out-Null

$mediaInfo = Get-ChildItem -LiteralPath $MediaDir -File -Recurse | Measure-Object Length -Sum
$dataInfo = Get-ChildItem -LiteralPath $DataDir -File -Recurse | Measure-Object Length -Sum
$sourceBytes = [int64](($mediaInfo.Sum + $dataInfo.Sum))
$drive = [IO.DriveInfo]::new((Split-Path -Qualifier $ArchiveDir))
$requiredBytes = [int64]($sourceBytes * 1.1 + $MinimumFreeGb * 1GB)
if ($drive.AvailableFreeSpace -lt $requiredBytes) {
    throw "Insufficient free space: need=$requiredBytes free=$($drive.AvailableFreeSpace)"
}

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$tarPath = Join-Path $ArchiveDir "media-data-$stamp.tar"
$encryptedPath = "$tarPath.qqbak"
$manifestPath = Join-Path $ArchiveDir "media-data-$stamp.manifest.json"
$tarExe = Join-Path $env:SystemRoot 'System32\tar.exe'
if (-not (Test-Path -LiteralPath $tarExe)) { throw "tar.exe not found: $tarExe" }

try {
    $mediaParent = Split-Path -Parent (Resolve-Path -LiteralPath $MediaDir).Path
    $dataParent = Split-Path -Parent (Resolve-Path -LiteralPath $DataDir).Path
    & $tarExe -cf $tarPath -C $mediaParent (Split-Path -Leaf $MediaDir) -C $dataParent (Split-Path -Leaf $DataDir)
    if ($LASTEXITCODE -ne 0) { throw "tar.exe failed: exit=$LASTEXITCODE" }
    $tarBytes = (Get-Item -LiteralPath $tarPath).Length

    $encrypted = Protect-QqaiBackupFile -InputFile $tarPath -OutputFile $encryptedPath -KeyFile $BackupKeyFile
    $inspect = Test-QqaiBackupFile -InputFile $encryptedPath -KeyFile $BackupKeyFile
    if (-not $inspect.hmacValid) { throw 'Media archive HMAC verification failed' }
    "$($encrypted.sha256)  $(Split-Path $encryptedPath -Leaf)" | Set-Content -LiteralPath "$encryptedPath.sha256" -Encoding ascii

    $manifest = [ordered]@{
        createdAt = (Get-Date).ToString('o')
        mediaDir = (Resolve-Path -LiteralPath $MediaDir).Path
        dataDir = (Resolve-Path -LiteralPath $DataDir).Path
        sourceFiles = $mediaInfo.Count + $dataInfo.Count
        sourceBytes = $sourceBytes
        archiveTarBytes = $tarBytes
        archive = Split-Path $encryptedPath -Leaf
        archiveBytes = $encrypted.encryptedBytes
        sha256 = $encrypted.sha256
        keyFingerprint = $encrypted.keyFingerprint
    }
    $manifest | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $manifestPath -Encoding UTF8
} finally {
    Remove-Item -LiteralPath $tarPath -Force -ErrorAction SilentlyContinue
}

$retention = Get-ChildItem -LiteralPath $ArchiveDir -Filter 'media-data-*.tar.qqbak' -File |
    Sort-Object LastWriteTime -Descending | Select-Object -Skip ([Math]::Max(1, $Keep))
foreach ($old in $retention) {
    if (-not $old.FullName.StartsWith((Resolve-Path -LiteralPath $ArchiveDir).Path, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Unsafe retention path: $($old.FullName)"
    }
    Remove-Item -LiteralPath $old.FullName -Force
    Remove-Item -LiteralPath ($old.FullName + '.sha256') -Force -ErrorAction SilentlyContinue
    $oldManifest = Join-Path $ArchiveDir ($old.Name -replace '\.tar\.qqbak$', '.manifest.json')
    Remove-Item -LiteralPath $oldManifest -Force -ErrorAction SilentlyContinue
}

$manifest | ConvertTo-Json -Depth 5
