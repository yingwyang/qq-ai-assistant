#!/usr/bin/env pwsh
# Redis 快照备份：redis-cli --rdb 导出 RDB 到 backups/redis，校验文件非空与 REDIS 魔数，输出 SHA-256，并按天数保留。
#
# 用法：pwsh backend/scripts/backup-redis.ps1
# 退出码：0 成功，1 失败（可由计划任务/告警捕获）。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$RedisHost = '127.0.0.1',
    [int]$RedisPort = 6379,
    [string]$RedisCli = 'D:\Redis\redis-cli.exe',
    [int]$Keep = 14,
    [string]$OutDir,
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [bool]$Encrypt = $true
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force
if ($Encrypt -and -not (Test-Path -LiteralPath $BackupKeyFile)) { throw "Backup encryption key not found: $BackupKeyFile" }
if (-not $OutDir) { $OutDir = Join-Path $RepoRoot 'backups\redis' }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

if (-not (Test-Path $RedisCli)) { throw "找不到 redis-cli：$RedisCli" }

$cfg = @{}
$envFile = Join-Path $RepoRoot 'backend\.env'
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') { $cfg[$matches[1]] = $matches[2].Trim() }
    }
}

$fileName = "dump-" + (Get-Date -Format 'yyyyMMdd-HHmmss') + ".rdb"
$outPath = Join-Path $OutDir $fileName
$oldAuth = $env:REDISCLI_AUTH
if ($cfg['REDIS_PASSWORD']) { $env:REDISCLI_AUTH = $cfg['REDIS_PASSWORD'] }

Push-Location $OutDir
try {
    # 该 MSYS 构建对绝对路径参数会做路径转换，因此在 OutDir 内用相对文件名
    & $RedisCli -h $RedisHost -p $RedisPort --rdb $fileName | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "redis-cli --rdb 失败（exit=$LASTEXITCODE）" }
} finally {
    Pop-Location
    $env:REDISCLI_AUTH = $oldAuth
}

if (-not (Test-Path $outPath)) { throw "备份文件未生成：$outPath" }
$len = (Get-Item $outPath).Length
if ($len -lt 16) { throw "备份文件过小：$len 字节" }
$magic = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($outPath)[0..4])
if ($magic -ne 'REDIS') { throw "备份文件魔数不是 REDIS：$magic" }

$sha = (Get-FileHash $outPath -Algorithm SHA256).Hash
$mb = [math]::Round($len / 1MB, 2)
Write-Host "[redis-backup] $outPath  $mb MB  sha256=$sha"
if ($Encrypt) {
    $encrypted = Protect-QqaiBackupFile -InputFile $outPath -OutputFile "$outPath.qqbak" -KeyFile $BackupKeyFile
    $inspect = Test-QqaiBackupFile -InputFile "$outPath.qqbak" -KeyFile $BackupKeyFile
    if (-not $inspect.hmacValid) { throw 'Redis encrypted backup HMAC verification failed' }
    "$($encrypted.sha256)  $(Split-Path $outPath -Leaf).qqbak" | Set-Content -LiteralPath "$outPath.qqbak.sha256" -Encoding ascii
    Write-Host "[redis-backup] encrypted $outPath.qqbak sha256=$($encrypted.sha256)"
}

if ($Keep -gt 0) {
    Get-ChildItem -Path $OutDir -Filter 'dump-*.rdb' -File |
        Where-Object { $_.FullName -ne $outPath -and $_.LastWriteTime -lt (Get-Date).AddDays(-$Keep) } |
        ForEach-Object {
            if (-not (Test-Path -LiteralPath ($_.FullName + '.qqbak'))) { return }
            foreach ($companion in @($_.FullName, $_.FullName + '.qqbak', $_.FullName + '.qqbak.sha256')) {
                Remove-Item $companion -Force -ErrorAction SilentlyContinue
            }
        }
}
Write-Host '[done] Redis 快照备份完成'
exit 0
