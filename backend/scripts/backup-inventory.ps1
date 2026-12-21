#!/usr/bin/env pwsh
# 备份资产只读盘点：核对最新 MySQL/Qdrant/Redis/媒体与配置备份、任务结果和恢复演练证据。
# 不读取备份正文、不修改备份、不接触生产数据库。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$QdrantRuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$OutputDir,
    [double]$MaxSnapshotAgeHours = 36,
    [double]$MaxRestoreDrillAgeDays = 8
)

$ErrorActionPreference = 'Stop'
if (-not $OutputDir) { $OutputDir = Join-Path $RepoRoot 'backups\logs' }
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null

$issues = [System.Collections.Generic.List[string]]::new()
$warnings = [System.Collections.Generic.List[string]]::new()
$now = Get-Date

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
    $mysql = [ordered]@{
        file = $mysqlLatest.FullName
        bytes = $mysqlLatest.Length
        createdAt = $mysqlLatest.LastWriteTime.ToString('o')
        sha256 = $actual
        hashMatches = ($expected -eq $actual)
        count = $mysqlFiles.Count
        totalBytes = [int64](($mysqlFiles | Measure-Object Length -Sum).Sum)
        encrypted = $false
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
        encrypted = $false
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
    $redis = [ordered]@{
        file = $redisFile.FullName
        bytes = $redisFile.Length
        createdAt = $redisFile.LastWriteTime.ToString('o')
        magic = $magic
        sha256 = (Get-FileHash -LiteralPath $redisFile.FullName -Algorithm SHA256).Hash
        encrypted = $false
    }
}

$media = Get-AreaStats (Join-Path $RepoRoot 'backups\media')
$data = Get-AreaStats (Join-Path $RepoRoot 'backups\data')
if (-not $media.exists) { $issues.Add('缺少媒体镜像目录') }
if (-not $data.exists) { $issues.Add('缺少运行时配置镜像目录') }

$tasks = [ordered]@{}
foreach ($name in 'qqai-db-backup', 'qqai-media-backup', 'qqai-restore-drill', 'qqai-redis-backup') {
    $task = Get-TaskState $name
    $tasks[$name] = $task
    if ($task.exists -and $task.lastTaskResult -ne 0) {
        $issues.Add("计划任务最近失败: $name exit=$($task.lastTaskResult)")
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
    scheduledTasks = $tasks
    encryption = [ordered]@{ enabled = $false; keyLocation = $null }
    secondCopy = [ordered]@{ configured = $false; path = $null }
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
