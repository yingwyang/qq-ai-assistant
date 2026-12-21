#!/usr/bin/env pwsh
# 备份资产只读盘点：核对最新 MySQL/Qdrant/Redis/媒体与配置备份、任务结果和恢复演练证据。
# 不读取备份正文、不修改备份、不接触生产数据库。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$QdrantRuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$OutputDir,
    [double]$MaxSnapshotAgeHours = 36,
    [double]$MaxRestoreDrillAgeDays = 8,
    [double]$MaxDeepAuditAgeDays = 9,
    [double]$MaxDisasterRecoveryDrillAgeDays = 45,
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [string]$ReplicaRoot = 'C:\QQAI-Backup-Replica',
    [switch]$DeepEncryptedHash
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force
if (-not $OutputDir) { $OutputDir = Join-Path $RepoRoot 'backups\logs' }
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null

$issues = [System.Collections.Generic.List[string]]::new()
$warnings = [System.Collections.Generic.List[string]]::new()
$now = Get-Date
$envCfg = @{}
$envFile = Join-Path $RepoRoot 'backend\.env'
if (Test-Path -LiteralPath $envFile) {
    Get-Content -LiteralPath $envFile | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $envCfg[$matches[1]] = $matches[2].Trim().Trim('"').Trim("'")
        }
    }
}
if (-not $envCfg['OPS_ALERT_WEBHOOK']) {
    $warnings.Add('OPS_ALERT_WEBHOOK 未配置，失败只能通过计划任务结果和日志发现')
}

function Get-AreaStats([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) {
        return [ordered]@{ exists = $false; files = 0; bytes = 0; newest = $null }
    }
    $files = @(Get-ChildItem -LiteralPath $Path -File -Recurse -ErrorAction SilentlyContinue)
    $newest = $files | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    return [ordered]@{
        exists = $true
        files = $files.Count
        bytes = [int64](($files | Measure-Object Length -Sum).Sum)
        newest = if ($newest) { $newest.LastWriteTime.ToString('o') } else { $null }
    }
}

function Get-TaskState([string]$Name) {
    try {
        $task = Get-ScheduledTask -TaskName $Name -ErrorAction Stop
        $info = Get-ScheduledTaskInfo -TaskName $Name -ErrorAction Stop
        return [ordered]@{
            exists = $true
            state = $task.State.ToString()
            lastRunTime = if ($info.LastRunTime.Year -gt 2000) { $info.LastRunTime.ToString('o') } else { $null }
            lastTaskResult = $info.LastTaskResult
            nextRunTime = if ($info.NextRunTime.Year -gt 2000) { $info.NextRunTime.ToString('o') } else { $null }
        }
    } catch {
        $warnings.Add("计划任务不可读取: $Name")
        return [ordered]@{ exists = $false; state = $null; lastRunTime = $null; lastTaskResult = $null; nextRunTime = $null }
    }
}

$mysqlFiles = @(Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'backups') -Filter 'qq_chat-*.sql' -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending)
$mysqlLatest = $mysqlFiles | Select-Object -First 1
$mysql = $null
if (-not $mysqlLatest) {
    $issues.Add('缺少 MySQL 备份')
} else {
    $shaPath = $mysqlLatest.FullName + '.sha256'
    $expected = if (Test-Path -LiteralPath $shaPath) { (Get-Content -LiteralPath $shaPath -Raw).Split()[0] } else { $null }
    $actual = (Get-FileHash -LiteralPath $mysqlLatest.FullName -Algorithm SHA256).Hash
    if (-not $expected) { $issues.Add('最新 MySQL 备份缺少 SHA-256 sidecar') }
    elseif ($actual -ne $expected) { $issues.Add('最新 MySQL 备份 SHA-256 不匹配') }
    $mysqlEncryptedFile = $mysqlLatest.FullName + '.qqbak'
    $mysqlEncrypted = $null
    $mysqlEncryptedBytes = $null
    $mysqlEncryptedSha = $null
    $mysqlEncryptedHmacValid = $null
    if (Test-Path -LiteralPath $mysqlEncryptedFile) {
        $mysqlEncrypted = $true
        $mysqlEncryptedBytes = (Get-Item -LiteralPath $mysqlEncryptedFile).Length
        $mysqlEncryptedSha = (Get-FileHash -LiteralPath $mysqlEncryptedFile -Algorithm SHA256).Hash
        if (Test-Path -LiteralPath $BackupKeyFile) {
            $mysqlEncryptedHmacValid = (Test-QqaiBackupFile -InputFile $mysqlEncryptedFile -KeyFile $BackupKeyFile).hmacValid
            if (-not $mysqlEncryptedHmacValid) { $issues.Add('最新 MySQL 加密副本 HMAC 校验失败') }
        } else {
            $issues.Add('缺少备份加密密钥，无法校验 MySQL 加密副本')
        }
    } else {
        $warnings.Add('最新 MySQL 备份尚无加密副本')
    }
    $mysql = [ordered]@{
        file = $mysqlLatest.FullName
        bytes = $mysqlLatest.Length
        createdAt = $mysqlLatest.LastWriteTime.ToString('o')
        sha256 = $actual
        hashMatches = ($expected -eq $actual)
        count = $mysqlFiles.Count
        totalBytes = [int64](($mysqlFiles | Measure-Object Length -Sum).Sum)
        encrypted = [bool]$mysqlEncrypted
        encryptedFile = if ($mysqlEncrypted) { $mysqlEncryptedFile } else { $null }
        encryptedBytes = $mysqlEncryptedBytes
        encryptedSha256 = $mysqlEncryptedSha
        encryptedHmacValid = $mysqlEncryptedHmacValid
        plaintextWithoutEncryptedCopy = @($mysqlFiles | Where-Object {
            -not (Test-Path -LiteralPath ($_.FullName + '.qqbak'))
        }).Count
    }
}

$restoreLog = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'backups\logs') -Filter 'restore-drill-*.log' -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$restoreDrill = $null
if (-not $restoreLog) {
    $issues.Add('缺少 MySQL 恢复演练日志')
} else {
    $text = Get-Content -LiteralPath $restoreLog.FullName -Raw -ErrorAction SilentlyContinue
    $ok = $text -match '(?m)^\[.*\] exit=0\s*$' -and $text -match '\[verify\] OK'
    $ageDays = [Math]::Round(($now - $restoreLog.LastWriteTime).TotalDays, 2)
    if (-not $ok) { $issues.Add('最近 MySQL 恢复演练未成功') }
    if ($ageDays -gt $MaxRestoreDrillAgeDays) { $issues.Add("MySQL 恢复演练已过期: $ageDays 天") }
    $restoreDrill = [ordered]@{
        log = $restoreLog.FullName
        createdAt = $restoreLog.LastWriteTime.ToString('o')
        ageDays = $ageDays
        successful = $ok
    }
}

$disasterDrillFile = Join-Path $RepoRoot 'backups\logs\disaster-recovery-drill-latest.json'
$disasterDrill = $null
if (-not (Test-Path -LiteralPath $disasterDrillFile)) {
    $issues.Add('缺少全资产灾难恢复演练报告')
} else {
    $drillReport = Get-Content -LiteralPath $disasterDrillFile -Raw | ConvertFrom-Json
    $drillAgeDays = [Math]::Round(($now - (Get-Item -LiteralPath $disasterDrillFile).LastWriteTime).TotalDays, 2)
    $coveredAssets = @($drillReport.assets | ForEach-Object { $_.asset })
    $requiredAssets = @('mysql', 'qdrant', 'redis', 'media-config-archive')
    $missingAssets = @($requiredAssets | Where-Object { $_ -notin $coveredAssets })
    if (-not [bool]$drillReport.success) { $issues.Add('最近全资产灾难恢复演练未成功') }
    if ($missingAssets.Count -gt 0) { $issues.Add("最近灾难恢复演练缺少资产: $($missingAssets -join ', ')") }
    if (-not [bool]$drillReport.workCleanupOk) { $issues.Add('最近灾难恢复演练临时数据未清理') }
    if ($drillAgeDays -gt $MaxDisasterRecoveryDrillAgeDays) {
        $issues.Add("全资产灾难恢复演练已过期: $drillAgeDays 天")
    }
    $disasterDrill = [ordered]@{
        report = $disasterDrillFile
        createdAt = $drillReport.finishedAt
        ageDays = $drillAgeDays
        successful = [bool]$drillReport.success
        coveredAssets = $coveredAssets
        missingAssets = $missingAssets
        workCleanupOk = [bool]$drillReport.workCleanupOk
        alertDelivered = [bool]$drillReport.alertDelivered
    }
}

$snapshotDir = Join-Path $QdrantRuntimeDir 'snapshots-export'
$manifestFile = Get-ChildItem -LiteralPath $snapshotDir -Filter 'snapshot-*.manifest.json' -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$qdrant = $null
if (-not $manifestFile) {
    $issues.Add('缺少 Qdrant 快照 manifest')
} else {
    $manifest = Get-Content -LiteralPath $manifestFile.FullName -Raw | ConvertFrom-Json
    $snapshotPath = Join-Path $snapshotDir $manifest.snapshot
    if (-not (Test-Path -LiteralPath $snapshotPath)) {
        $issues.Add('Qdrant manifest 指向的快照不存在')
        $hashMatches = $false
        $ageHours = $null
        $snapshotBytes = $null
    } else {
        $snapshotFile = Get-Item -LiteralPath $snapshotPath
        $hash = (Get-FileHash -LiteralPath $snapshotPath -Algorithm SHA256).Hash.ToLowerInvariant()
        $hashMatches = ($hash -eq $manifest.sha256)
        $ageHours = [Math]::Round(($now - $snapshotFile.LastWriteTime).TotalHours, 2)
        $snapshotBytes = $snapshotFile.Length
        if (-not $hashMatches) { $issues.Add('Qdrant 快照 SHA-256 不匹配') }
        if ($ageHours -gt $MaxSnapshotAgeHours) { $issues.Add("Qdrant 快照已过期: $ageHours 小时") }
    }
    $qdrant = [ordered]@{
        manifest = $manifestFile.FullName
        snapshot = $manifest.snapshot
        collection = $manifest.collection
        points = $manifest.points
        bytes = $snapshotBytes
        ageHours = $ageHours
        hashMatches = $hashMatches
        encrypted = [bool]$manifest.encrypted
        encryptedSnapshot = $manifest.encryptedSnapshot
        encryptedBytes = $manifest.encryptedBytes
        encryptedSha256 = $manifest.encryptedSha256
        encryptedHmacValid = $null
    }
    if ($manifest.encryptedSnapshot) {
        $qdrantEncryptedPath = Join-Path $snapshotDir $manifest.encryptedSnapshot
        if (-not (Test-Path -LiteralPath $qdrantEncryptedPath)) {
            $issues.Add('Qdrant 加密快照不存在')
        } elseif (-not (Test-Path -LiteralPath $BackupKeyFile)) {
            $issues.Add('缺少备份加密密钥，无法校验 Qdrant 加密快照')
        } else {
            $qdrant.encryptedHmacValid = (Test-QqaiBackupFile -InputFile $qdrantEncryptedPath -KeyFile $BackupKeyFile).hmacValid
            if (-not $qdrant.encryptedHmacValid) { $issues.Add('Qdrant 加密快照 HMAC 校验失败') }
        }
    } else {
        $warnings.Add('最新 Qdrant 快照尚无加密副本')
    }
}

$redisDir = Join-Path $RepoRoot 'backups\redis'
$redisFile = Get-ChildItem -LiteralPath $redisDir -Filter 'dump-*.rdb' -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$redis = $null
if (-not $redisFile) {
    $issues.Add('缺少 Redis RDB 备份')
} else {
    $stream = [System.IO.File]::OpenRead($redisFile.FullName)
    try {
        $magicBytes = New-Object byte[] 5
        $read = $stream.Read($magicBytes, 0, 5)
    } finally {
        $stream.Dispose()
    }
    $magic = if ($read -eq 5) { [System.Text.Encoding]::ASCII.GetString($magicBytes) } else { '' }
    if ($magic -ne 'REDIS') { $issues.Add('Redis RDB 魔数无效') }
    $redisEncryptedFile = $redisFile.FullName + '.qqbak'
    $redisEncrypted = Test-Path -LiteralPath $redisEncryptedFile
    $redisEncryptedHmacValid = $null
    if ($redisEncrypted) {
        if (-not (Test-Path -LiteralPath $BackupKeyFile)) {
            $issues.Add('缺少备份加密密钥，无法校验 Redis 加密副本')
        } else {
            $redisEncryptedHmacValid = (Test-QqaiBackupFile -InputFile $redisEncryptedFile -KeyFile $BackupKeyFile).hmacValid
            if (-not $redisEncryptedHmacValid) { $issues.Add('Redis 加密副本 HMAC 校验失败') }
        }
    } else {
        $warnings.Add('最新 Redis 备份尚无加密副本')
    }
    $redis = [ordered]@{
        file = $redisFile.FullName
        bytes = $redisFile.Length
        createdAt = $redisFile.LastWriteTime.ToString('o')
        magic = $magic
        sha256 = (Get-FileHash -LiteralPath $redisFile.FullName -Algorithm SHA256).Hash
        encrypted = $redisEncrypted
        encryptedFile = if ($redisEncrypted) { $redisEncryptedFile } else { $null }
        encryptedHmacValid = $redisEncryptedHmacValid
    }
}

$media = Get-AreaStats (Join-Path $RepoRoot 'backups\media')
$data = Get-AreaStats (Join-Path $RepoRoot 'backups\data')
if (-not $media.exists) { $issues.Add('缺少媒体镜像目录') }
if (-not $data.exists) { $issues.Add('缺少运行时配置镜像目录') }

$archiveDir = Join-Path $RepoRoot 'backups\media-archive'
$archiveManifestFile = Get-ChildItem -LiteralPath $archiveDir -Filter 'media-data-*.manifest.json' -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$mediaArchive = $null
if (-not $archiveManifestFile) {
    $issues.Add('缺少媒体加密归档 manifest')
} else {
    $archiveManifest = Get-Content -LiteralPath $archiveManifestFile.FullName -Raw | ConvertFrom-Json
    $archivePath = Join-Path $archiveDir $archiveManifest.archive
    $archiveExists = Test-Path -LiteralPath $archivePath
    $archiveSidecar = Test-Path -LiteralPath ($archivePath + '.sha256')
    $archiveHmac = $null
    if (-not $archiveExists) {
        $issues.Add('媒体加密归档不存在')
    } elseif (-not $archiveSidecar) {
        $issues.Add('媒体加密归档缺少 SHA-256 sidecar')
    } elseif ($DeepEncryptedHash) {
        if (-not (Test-Path -LiteralPath $BackupKeyFile)) { $issues.Add('缺少备份加密密钥，无法校验媒体加密归档') }
        else { $archiveHmac = (Test-QqaiBackupFile -InputFile $archivePath -KeyFile $BackupKeyFile).hmacValid }
        if ($archiveHmac -eq $false) { $issues.Add('媒体加密归档 HMAC 校验失败') }
        $expectedArchiveHash = (Get-Content -LiteralPath ($archivePath + '.sha256') -Raw).Split()[0]
        $actualArchiveHash = (Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash
        if ($expectedArchiveHash -ne $actualArchiveHash) { $issues.Add('媒体加密归档 SHA-256 不匹配') }
    }
    $mediaArchive = [ordered]@{
        manifest = $archiveManifestFile.FullName
        archive = $archiveManifest.archive
        exists = $archiveExists
        bytes = $archiveManifest.archiveBytes
        sourceFiles = $archiveManifest.sourceFiles
        sourceBytes = $archiveManifest.sourceBytes
        sha256 = $archiveManifest.sha256
        keyFingerprint = $archiveManifest.keyFingerprint
        encrypted = $archiveExists
        deepHashChecked = [bool]$DeepEncryptedHash
        encryptedHmacValid = $archiveHmac
    }
}

$tasks = [ordered]@{}
foreach ($name in 'qqai-db-backup', 'qqai-media-backup', 'qqai-redis-backup', 'QQAI-Qdrant-Backup',
        'qqai-media-archive', 'qqai-restore-drill', 'qqai-backup-ops', 'qqai-backup-deep-audit',
        'qqai-disaster-recovery-drill') {
    $task = Get-TaskState $name
    $tasks[$name] = $task
    if ($task.exists -and $task.state -eq 'Disabled') {
        $issues.Add("计划任务已禁用: $name")
    }
    # 267009 means running; 267011 means the newly registered task has not run yet.
    if ($task.exists -and $task.lastRunTime -and $task.lastTaskResult -notin @(0, 267009, 267011)) {
        $issues.Add("计划任务最近失败: $name exit=$($task.lastTaskResult)")
    }
}

$deepTask = $tasks['qqai-backup-deep-audit']
if (-not $deepTask.lastRunTime) {
    $issues.Add('每周备份深度审计尚未运行')
} else {
    $deepAgeDays = [Math]::Round(($now - [datetime]::Parse($deepTask.lastRunTime)).TotalDays, 2)
    if ($deepAgeDays -gt $MaxDeepAuditAgeDays) {
        $issues.Add("每周备份深度审计已过期: $deepAgeDays 天")
    }
}

$replicaManifestPath = Join-Path $ReplicaRoot 'replica-manifest-latest.json'
$replica = $null
if (-not (Test-Path -LiteralPath $replicaManifestPath)) {
    $warnings.Add('未配置第二副本 manifest')
} else {
    $replicaManifest = Get-Content -LiteralPath $replicaManifestPath -Raw | ConvertFrom-Json
    $contentHashedAssets = @($replicaManifest.assets | Where-Object {
        $_.verification -in @('content-sha256', 'content-sha256-after-copy', 'destination-content-vs-sidecar')
    } | ForEach-Object { $_.type })
    $replica = [ordered]@{
        configured = $true
        manifest = $replicaManifestPath
        createdAt = $replicaManifest.createdAt
        locationType = $replicaManifest.locationType
        offsiteVerified = [bool]$replicaManifest.offsiteVerified
        keyCopied = [bool]$replicaManifest.keyCopied
        assetCount = @($replicaManifest.assets).Count
        allHashesMatch = (@($replicaManifest.assets | Where-Object { -not $_.hashMatches }).Count -eq 0)
        contentHashedAssets = $contentHashedAssets
        verification = @($replicaManifest.assets | ForEach-Object {
            [ordered]@{ type = $_.type; method = $_.verification }
        })
        success = [bool]$replicaManifest.success
    }
    if (-not $replica.success -or -not $replica.allHashesMatch) {
        $issues.Add('第二副本 manifest 显示复制失败或哈希不一致')
    }
    if (-not $replica.offsiteVerified) {
        $warnings.Add('当前第二副本仍是同机副本，尚未满足真正异地灾备')
    }
    if ($contentHashedAssets.Count -eq 0) {
        $warnings.Add('第二副本最近一次使用大小/时间或 sidecar 核对；内容哈希由每周日深审计执行')
    }
}

$report = [ordered]@{
    checkedAt = $now.ToString('o')
    repoRoot = $RepoRoot
    mysql = $mysql
    mysqlRestoreDrill = $restoreDrill
    qdrant = $qdrant
    redis = $redis
    mediaMirror = $media
    dataMirror = $data
    mediaArchive = $mediaArchive
    disasterRecoveryDrill = $disasterDrill
    scheduledTasks = $tasks
    encryption = [ordered]@{
        enabled = ($mysql -and $mysql.encrypted -and $qdrant -and $qdrant.encrypted -and $redis -and $redis.encrypted -and $mediaArchive -and $mediaArchive.encrypted)
        keyFile = $BackupKeyFile
        keyPresent = (Test-Path -LiteralPath $BackupKeyFile)
        keyFingerprint = if (Test-Path -LiteralPath $BackupKeyFile) { Get-QqaiBackupKeyFingerprint $BackupKeyFile } else { $null }
        mysqlEncrypted = ($mysql -and $mysql.encrypted)
        qdrantEncrypted = ($qdrant -and $qdrant.encrypted)
        redisEncrypted = ($redis -and $redis.encrypted)
        mediaArchiveEncrypted = ($mediaArchive -and $mediaArchive.encrypted)
    }
    alerting = [ordered]@{
        webhookConfigured = [bool]$envCfg['OPS_ALERT_WEBHOOK']
    }
    secondCopy = if ($replica) { $replica } else { [ordered]@{ configured = $false; path = $ReplicaRoot } }
    issues = @($issues)
    warnings = @($warnings)
    healthy = ($issues.Count -eq 0)
}

$stamp = $now.ToString('yyyyMMdd-HHmmss')
$reportPath = Join-Path $OutputDir "backup-inventory-$stamp.json"
$json = $report | ConvertTo-Json -Depth 8
$json | Set-Content -LiteralPath $reportPath -Encoding UTF8
$json | Set-Content -LiteralPath (Join-Path $OutputDir 'backup-inventory-latest.json') -Encoding UTF8
$json
if (-not $report.healthy) { exit 2 }
