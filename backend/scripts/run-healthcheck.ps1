#!/usr/bin/env pwsh
# 定时任务用的健康检查包装：把输出追加到 backups/logs/health-<yyyyMMdd>.log，并清理 14 天前日志。
# 失败（exit != 0）时，如果配置了 OPS_ALERT_WEBHOOK（backend/.env 或 -WebhookUrl），发送告警。
# 退出码与 healthcheck.ps1 一致（0 正常，1 有 FAIL）。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [int]$LogRetentionDays = 14,
    [string]$WebhookUrl
)

$ErrorActionPreference = 'Continue'
$logDir = Join-Path $RepoRoot 'backups\logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$logFile = Join-Path $logDir ("health-" + (Get-Date -Format 'yyyyMMdd') + ".log")
$script = Join-Path $PSScriptRoot 'healthcheck.ps1'

if (-not $WebhookUrl) {
    $envFile = Join-Path $RepoRoot 'backend\.env'
    if (Test-Path $envFile) {
        $line = Get-Content $envFile | Where-Object { $_ -match '^\s*OPS_ALERT_WEBHOOK\s*=' } | Select-Object -Last 1
        if ($line) { $WebhookUrl = ($line -split '=', 2)[1].Trim() }
    }
}

$output = & pwsh -NoProfile -File $script 2>&1 | Out-String
$code = $LASTEXITCODE
$stamp = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
$entry = "[{0}] exit={1}`n{2}`n" -f $stamp, $code, $output
Add-Content -Path $logFile -Value $entry -Encoding UTF8

if ($code -ne 0 -and $WebhookUrl) {
    $tail = if ($output.Length -gt 1500) { $output.Substring($output.Length - 1500) } else { $output }
    $body = @{ text = "[qqai healthcheck] $stamp exit=$code`n$tail" } | ConvertTo-Json -Depth 4
    try {
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 10 | Out-Null
        Add-Content -Path $logFile -Value "[$stamp] 已发送告警 webhook" -Encoding UTF8
    } catch {
        Add-Content -Path $logFile -Value "[$stamp] webhook 发送失败: $($_.Exception.Message)" -Encoding UTF8
    }
}

Get-ChildItem -Path $logDir -Filter 'health-*.log' -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue

exit $code
