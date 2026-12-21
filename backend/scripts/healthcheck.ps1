#!/usr/bin/env pwsh
# 运维健康检查：后端、RabbitMQ 队列、RAG 待索引、embedding sidecar、Redis、磁盘。
# 退出码：0 = 全部通过（允许 warning）；1 = 有 FAIL。
#
# 用法：
#   pwsh backend/scripts/healthcheck.ps1
#   pwsh backend/scripts/healthcheck.ps1 -MaxKbPending 1000 -MinDiskFreeGb 10
#   pwsh backend/scripts/healthcheck.ps1 -WebhookUrl https://example/hook
#
# 说明：
# - 后端、RabbitMQ、MySQL 连接信息来自 backend/.env。
# - sidecar 默认只告警不致命（挂了会降级为关键词检索）；加 -RequireSidecar 变致命。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$BaseUrl = 'http://127.0.0.1:8081',
    [string]$SidecarUrl = 'http://127.0.0.1:8099',
    [string]$RabbitUrl = 'http://127.0.0.1:15672',
    [int]$MaxQueue = 500,
    [int]$MaxKbPending = 5000,
    [int]$MinDiskFreeGb = 5,
    [switch]$RequireSidecar,
    [string]$WebhookUrl,
    [string]$MysqlBin,
    [string]$RedisHost = '127.0.0.1',
    [int]$RedisPort = 6379,
    [string]$RedisCli = 'D:\Redis\redis-cli.exe'
)

$ErrorActionPreference = 'Stop'
$results = New-Object System.Collections.Generic.List[object]

function Add-Result {
    param([string]$Name, [string]$Status, [string]$Detail)
    $results.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail })
}

function Read-DotEnv {
    param([string]$Path)
    $cfg = @{}
    if (-not (Test-Path $Path)) { return $cfg }
    Get-Content $Path | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $cfg[$matches[1]] = $matches[2].Trim()
        }
    }
    return $cfg
}

function Resolve-MysqlTool {
    param([string]$Name)
    if ($MysqlBin) {
        $p = Join-Path $MysqlBin "$Name.exe"
        if (Test-Path $p) { return $p }
    }
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($root in @(
            'D:\Program Files\MySQL\MySQL Server 9.5\bin',
            'C:\Program Files\MySQL\MySQL Server 8.0\bin',
            'C:\Program Files\MySQL\MySQL Server 8.4\bin')) {
        $p = Join-Path $root "$Name.exe"
        if (Test-Path $p) { return $p }
    }
    return $null
}

$cfg = Read-DotEnv -Path (Join-Path $RepoRoot 'backend\.env')

# 1) 后端健康
try {
    $resp = Invoke-WebRequest -Uri "$BaseUrl/api/system/health" -UseBasicParsing -TimeoutSec 10
    if ($resp.StatusCode -eq 200) {
        Add-Result 'backend' 'OK' "HTTP 200 ($BaseUrl)"
    } else {
        Add-Result 'backend' 'FAIL' "HTTP $($resp.StatusCode)"
    }
} catch {
    Add-Result 'backend' 'FAIL' "不可达：$($_.Exception.Message)"
}

# 2) RabbitMQ 队列
$rabbitUser = if ($cfg['RABBITMQ_USERNAME']) { $cfg['RABBITMQ_USERNAME'] } else { 'guest' }
$rabbitPass = if ($cfg['RABBITMQ_PASSWORD']) { $cfg['RABBITMQ_PASSWORD'] } else { 'guest' }
$auth = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${rabbitUser}:${rabbitPass}"))
$authHeader = @{ Authorization = "Basic $auth" }
try {
    $queues = Invoke-RestMethod -Uri "$RabbitUrl/api/queues/%2F" -Headers $authHeader -TimeoutSec 10
    $kb = $queues | Where-Object { $_.name -eq 'kb.index.queue' }
    $dlq = $queues | Where-Object { $_.name -eq 'kb.index.dlq' }
    $kbDepth = if ($kb) { [int]$kb.messages_ready + [int]$kb.messages_unacknowledged } else { 0 }
    $dlqDepth = if ($dlq) { [int]$dlq.messages } else { 0 }
    $kbStatus = if ($kbDepth -gt $MaxQueue) { 'FAIL' } else { 'OK' }
    Add-Result 'kb.index.queue' $kbStatus "ready+unacked=$kbDepth（阈值 $MaxQueue）"
    $dlqStatus = if ($dlqDepth -gt 0) { 'FAIL' } else { 'OK' }
    Add-Result 'kb.index.dlq' $dlqStatus "messages=$dlqDepth"
} catch {
    Add-Result 'rabbitmq' 'FAIL' "管理接口不可达：$($_.Exception.Message)"
}

# 3) RAG 待索引（直接查 MySQL，避免依赖管理员 token）
$mysql = Resolve-MysqlTool 'mysql'
if ($mysql -and $cfg['DB_PASSWORD']) {
    $dbUrl = $cfg['DB_URL']
    $dbHost = '127.0.0.1'; $dbPort = '3306'; $dbName = 'qq_chat'
    if ($dbUrl -and $dbUrl -match 'jdbc:mysql://([^:/]+):(\d+)/([^?]+)') {
        $dbHost = $matches[1]; $dbPort = $matches[2]; $dbName = $matches[3]
    }
    $dbUser = if ($cfg['DB_USERNAME']) { $cfg['DB_USERNAME'] } else { 'root' }
    $cleanedContent = "TRIM(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE("
    $cleanedContent += "m.content, '\\[CQ:[^]]*\\]', ' '), "
    $cleanedContent += "'\\[(图片已过期|视频已过期|媒体已过期|语音转码失败)\\]', ' '), '\\s+', ' '))"
    $sql = "SELECT COUNT(*) FROM messages m WHERE m.message_type IN ('TEXT','AT','REPLY','APP') "
    $sql += "AND m.deleted=0 AND m.recalled=0 AND m.archived=0 "
    $sql += "AND CHAR_LENGTH($cleanedContent) >= 2 "
    $sql += "AND $cleanedContent NOT REGEXP '^(/?images?/\\S+|/uploads/\\S+|https?://\\S+)$' "
    $sql += "AND NOT EXISTS (SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)"
    $oldPwd = $env:MYSQL_PWD
    $env:MYSQL_PWD = $cfg['DB_PASSWORD']
    try {
        $pending = & $mysql "--host=$dbHost" "--port=$dbPort" "--user=$dbUser" '-N' '-B' '-e' $sql $dbName
        $pending = [int]($pending | Select-Object -First 1)
        $status = if ($pending -gt $MaxKbPending) { 'FAIL' } else { 'OK' }
        Add-Result 'rag.pending' $status "pending=$pending（阈值 $MaxKbPending）"
    } catch {
        Add-Result 'rag.pending' 'WARN' "查询失败：$($_.Exception.Message)"
    } finally {
        $env:MYSQL_PWD = $oldPwd
    }
} else {
    Add-Result 'rag.pending' 'WARN' '缺少 mysql 客户端或 DB_PASSWORD，跳过'
}

# 4) embedding sidecar
try {
    $r = Invoke-RestMethod -Uri "$SidecarUrl/health" -TimeoutSec 10
    if ($r.status -eq 'ok') {
        Add-Result 'embedding.sidecar' 'OK' "dim=$($r.dim)"
    } else {
        $status = if ($RequireSidecar) { 'FAIL' } else { 'WARN' }
        Add-Result 'embedding.sidecar' $status "status=$($r.status)（懒加载中？）"
    }
} catch {
    $status = if ($RequireSidecar) { 'FAIL' } else { 'WARN' }
    Add-Result 'embedding.sidecar' $status "不可达（检索会降级为关键词）"
}

# 5) Redis（限流/JWT 黑名单共享层；故障时应用回退内存，所以只告警不致命）
$redisBin = $RedisCli
if (-not (Test-Path $redisBin)) {
    $cmd = Get-Command 'redis-cli' -ErrorAction SilentlyContinue
    if ($cmd) { $redisBin = $cmd.Source }
}
if (Test-Path $redisBin) {
    $oldRedisAuth = $env:REDISCLI_AUTH
    if ($cfg['REDIS_PASSWORD']) { $env:REDISCLI_AUTH = $cfg['REDIS_PASSWORD'] }
    try {
        $pong = & $redisBin -h $RedisHost -p $RedisPort ping 2>&1 | Select-Object -First 1
        if ("$pong" -match 'PONG') {
            Add-Result 'redis' 'OK' "$RedisHost`:$RedisPort PONG"
        } else {
            Add-Result 'redis' 'WARN' "不可达（应用回退内存）：$pong"
        }
    } catch {
        Add-Result 'redis' 'WARN' "PING 失败（应用回退内存）：$($_.Exception.Message)"
    } finally {
        $env:REDISCLI_AUTH = $oldRedisAuth
    }
} else {
    Add-Result 'redis' 'WARN' "找不到 redis-cli（$RedisCli），跳过"
}

# 6) 磁盘
try {
    $drive = (Get-Item $RepoRoot).PSDrive
    $freeGb = [math]::Round($drive.Free / 1GB, 1)
    $status = if ($freeGb -lt $MinDiskFreeGb) { 'FAIL' } else { 'OK' }
    Add-Result 'disk' $status "剩余 ${freeGb} GB（阈值 $MinDiskFreeGb GB）"
} catch {
    Add-Result 'disk' 'WARN' "无法读取磁盘信息：$($_.Exception.Message)"
}

# 输出
$failed = @($results | Where-Object { $_.Status -eq 'FAIL' })
$warned = @($results | Where-Object { $_.Status -eq 'WARN' })
Write-Host ("[healthcheck] {0}  OK={1} WARN={2} FAIL={3}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'),
    @($results | Where-Object { $_.Status -eq 'OK' }).Count, $warned.Count, $failed.Count)
$results | ForEach-Object {
    $line = "  [{0,-4}] {1,-18} {2}" -f $_.Status, $_.Name, $_.Detail
    if ($_.Status -eq 'FAIL') { Write-Host $line -ForegroundColor Red }
    elseif ($_.Status -eq 'WARN') { Write-Host $line -ForegroundColor Yellow }
    else { Write-Host $line }
}

if ($WebhookUrl) {
    $text = "[qqai healthcheck] FAIL=$($failed.Count) WARN=$($warned.Count)`n" +
        (($results | ForEach-Object { "$($_.Status) $($_.Name): $($_.Detail)" }) -join "`n")
    try {
        $body = @{ text = $text } | ConvertTo-Json -Depth 4
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 10 | Out-Null
        Write-Host '[healthcheck] 已发送告警 webhook'
    } catch {
        Write-Host "[healthcheck] webhook 发送失败：$($_.Exception.Message)" -ForegroundColor Yellow
    }
}

if ($failed.Count -gt 0) { exit 1 }
exit 0
