#!/usr/bin/env pwsh
# Read-only RAG backlog inventory. Writes machine-readable distribution data and
# can emit the pending group IDs consumed by bench/rag/backfill_kb.py.

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$OutputDir,
    [string]$GroupsFile,
    [int]$TopGroups = 100,
    [int64]$ImportedCheckpointId = 190813,
    [int]$MaxPending = 5000,
    [switch]$FailOnPending,
    [string]$WebhookUrl
)

$ErrorActionPreference = 'Stop'
if (-not $OutputDir) { $OutputDir = Join-Path $RepoRoot 'backups\logs' }
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null

function Read-DotEnv {
    param([string]$Path)
    $result = @{}
    if (-not (Test-Path -LiteralPath $Path)) { return $result }
    Get-Content -LiteralPath $Path | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $result[$matches[1]] = $matches[2].Trim().Trim('"').Trim("'")
        }
    }
    return $result
}

function Resolve-MysqlExe {
    $command = Get-Command mysql -ErrorAction SilentlyContinue
    if ($command) {
        if ($command.Source -match '\.cmd$') {
            $candidate = Join-Path (Split-Path -Parent $command.Source) '..\packages\defaultsqlserver\current\bin\mysql.exe'
            if (Test-Path -LiteralPath $candidate) { return (Resolve-Path $candidate).Path }
        }
        return $command.Source
    }
    foreach ($root in @(
            'D:\Program Files\MySQL\MySQL Server 9.5\bin',
            'C:\Program Files\MySQL\MySQL Server 8.0\bin',
            'C:\Program Files\MySQL\MySQL Server 8.4\bin')) {
        $candidate = Join-Path $root 'mysql.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    throw '找不到 mysql 客户端'
}

$repo = (Resolve-Path -LiteralPath $RepoRoot).Path
$cfg = Read-DotEnv (Join-Path $repo 'backend\.env')
if (-not $WebhookUrl) { $WebhookUrl = $cfg['OPS_ALERT_WEBHOOK'] }
$dbUrl = $cfg['DB_URL']
$dbHost = '127.0.0.1'
$dbPort = '3306'
$dbName = 'qq_chat'
if ($dbUrl -and $dbUrl -match 'jdbc:mysql://([^:/]+):(\d+)/([^?]+)') {
    $dbHost = $matches[1]
    $dbPort = $matches[2]
    $dbName = $matches[3]
}
$dbUser = if ($cfg['DB_USERNAME']) { $cfg['DB_USERNAME'] } else { 'root' }
$mysql = Resolve-MysqlExe
$cleanedContent = "TRIM(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE("
$cleanedContent += "m.content, '\\[CQ:[^]]*\\]', ' '), "
$cleanedContent += "'\\[(图片已过期|视频已过期|媒体已过期|语音转码失败)\\]', ' '), '\\s+', ' '))"
$eligiblePredicate = "m.message_type IN ('TEXT','AT','REPLY','APP') "
$eligiblePredicate += "AND m.deleted=0 AND m.recalled=0 AND m.archived=0 "
$eligiblePredicate += "AND CHAR_LENGTH($cleanedContent) >= 2 "
$eligiblePredicate += "AND $cleanedContent NOT REGEXP '^(/?images?/\\S+|/uploads/\\S+|https?://\\S+)$'"
$pendingPredicate = "$eligiblePredicate AND NOT EXISTS (SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)"

function Invoke-JsonQuery {
    param([Parameter(Mandatory)][string]$Sql)
    $oldPwd = $env:MYSQL_PWD
    $env:MYSQL_PWD = $cfg['DB_PASSWORD']
    try {
        $raw = & $mysql "--host=$dbHost" "--port=$dbPort" "--user=$dbUser" `
            '--default-character-set=utf8mb4' '-N' '-B' '-e' $Sql $dbName
        if ($LASTEXITCODE -ne 0) { throw "MySQL 查询失败，exit=$LASTEXITCODE" }
        $text = ($raw | Out-String).Trim()
        if (-not $text -or $text -eq 'NULL') { return $null }
        return ($text | ConvertFrom-Json -Depth 20)
    } finally {
        $env:MYSQL_PWD = $oldPwd
    }
}

$total = Invoke-JsonQuery @"
SELECT JSON_OBJECT(
  'pending', COUNT(*),
  'distinctGroups', COUNT(DISTINCT m.group_id),
  'distinctAccounts', COUNT(DISTINCT COALESCE(NULLIF(m.self_qq,''),'<null>')),
  'minSendTime', DATE_FORMAT(MIN(m.send_time), '%Y-%m-%d %H:%i:%s'),
  'maxSendTime', DATE_FORMAT(MAX(m.send_time), '%Y-%m-%d %H:%i:%s'),
  'pendingAtOrBeforeCheckpoint', SUM(m.id <= $ImportedCheckpointId),
  'pendingAfterCheckpoint', SUM(m.id > $ImportedCheckpointId)
) FROM messages m WHERE $pendingPredicate;
"@

$byType = Invoke-JsonQuery @"
SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT('type', message_type, 'pending', pending)), JSON_ARRAY())
FROM (
  SELECT m.message_type, COUNT(*) AS pending
  FROM messages m WHERE $pendingPredicate
  GROUP BY m.message_type ORDER BY pending DESC
) t;
"@

$byAccount = Invoke-JsonQuery @"
SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT(
  'selfQq', self_qq, 'pending', pending, 'distinctGroups', group_count
)), JSON_ARRAY())
FROM (
  SELECT COALESCE(NULLIF(m.self_qq,''),'<null>') AS self_qq,
         COUNT(*) AS pending, COUNT(DISTINCT m.group_id) AS group_count
  FROM messages m WHERE $pendingPredicate
  GROUP BY COALESCE(NULLIF(m.self_qq,''),'<null>')
  ORDER BY pending DESC
) t;
"@

$byMonth = Invoke-JsonQuery @"
SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT('month', month_key, 'pending', pending)), JSON_ARRAY())
FROM (
  SELECT DATE_FORMAT(m.send_time, '%Y-%m') AS month_key, COUNT(*) AS pending
  FROM messages m WHERE $pendingPredicate
  GROUP BY DATE_FORMAT(m.send_time, '%Y-%m') ORDER BY month_key
) t;
"@

$groups = Invoke-JsonQuery @"
SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT(
  'groupId', group_id, 'groupName', group_name, 'selfQq', self_qq,
  'eligible', eligible, 'indexed', indexed, 'pending', pending,
  'minSendTime', min_send_time, 'maxSendTime', max_send_time
)), JSON_ARRAY())
FROM (
  SELECT m.group_id, COALESCE(MAX(m.group_name),'') AS group_name,
         COALESCE(NULLIF(MAX(m.self_qq),''),'') AS self_qq,
         COUNT(*) AS eligible,
         SUM(EXISTS(SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)) AS indexed,
         SUM(NOT EXISTS(SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)) AS pending,
         DATE_FORMAT(MIN(m.send_time),'%Y-%m-%d %H:%i:%s') AS min_send_time,
         DATE_FORMAT(MAX(m.send_time),'%Y-%m-%d %H:%i:%s') AS max_send_time
  FROM messages m
  WHERE $eligiblePredicate
  GROUP BY m.group_id
  HAVING pending > 0
  ORDER BY pending DESC
  LIMIT $TopGroups
) t;
"@

$embeddings = Invoke-JsonQuery @"
SELECT JSON_OBJECT(
  'chunks', COUNT(*), 'messages', COUNT(DISTINCT message_id),
  'groups', COUNT(DISTINCT group_id),
  'minMessageId', MIN(message_id), 'maxMessageId', MAX(message_id),
  'minCreatedAt', DATE_FORMAT(MIN(created_at), '%Y-%m-%d %H:%i:%s'),
  'maxCreatedAt', DATE_FORMAT(MAX(created_at), '%Y-%m-%d %H:%i:%s')
) FROM message_embedding;
"@

$sync = Invoke-JsonQuery @"
SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT(
  'status', status, 'operation', operation, 'rowCount', row_count,
  'lastUpdated', last_updated
)), JSON_ARRAY())
FROM (
  SELECT status, operation, COUNT(*) AS row_count,
         DATE_FORMAT(MAX(updated_at),'%Y-%m-%d %H:%i:%s') AS last_updated
  FROM kb_vector_sync GROUP BY status, operation ORDER BY row_count DESC
) t;
"@

$checkedAt = Get-Date
$healthy = [int64]$total.pending -le $MaxPending
$report = [ordered]@{
    checkedAt = $checkedAt.ToString('o')
    database = "$dbHost`:$dbPort/$dbName"
    threshold = $MaxPending
    healthy = $healthy
    importedCheckpointId = $ImportedCheckpointId
    total = $total
    byType = @($byType)
    byAccount = @($byAccount)
    byMonth = @($byMonth)
    topPendingGroups = @($groups)
    embeddings = $embeddings
    vectorSync = @($sync)
}

$stamp = $checkedAt.ToString('yyyyMMdd-HHmmss')
$json = $report | ConvertTo-Json -Depth 20
$json | Set-Content -LiteralPath (Join-Path $OutputDir "rag-pending-$stamp.json") -Encoding UTF8
$json | Set-Content -LiteralPath (Join-Path $OutputDir 'rag-pending-latest.json') -Encoding UTF8

if ($GroupsFile) {
    $groupPath = [IO.Path]::GetFullPath($GroupsFile)
    New-Item -ItemType Directory -Path (Split-Path -Parent $groupPath) -Force | Out-Null
    @($groups | ForEach-Object { $_.groupId } | Sort-Object -Unique) |
        Set-Content -LiteralPath $groupPath -Encoding ascii
}

$json
if ($FailOnPending -and -not $healthy) {
    if ($WebhookUrl) {
        $message = "[qqai rag-backlog-audit] pending=$($total.pending) threshold=$MaxPending groups=$($total.distinctGroups)"
        $body = @{ text = $message } | ConvertTo-Json -Depth 3
        try {
            Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
                -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 15 | Out-Null
        } catch {
            Write-Warning "失败告警 webhook 发送失败: $($_.Exception.Message)"
        }
    }
    exit 2
}
exit 0
