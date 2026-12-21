#!/usr/bin/env pwsh
# 每周恢复演练包装：执行 db-backup.ps1 -Verify（备份 + 恢复到临时库 + 逐表核对行数），
# 输出追加到 backups/logs/restore-drill-<yyyyMMdd>.log；失败时发送 webhook 告警。
#
# 用法：pwsh backend/scripts/run-restore-drill.ps1
# 退出码：db-backup.ps1 的退出码（0 成功，1 失败）。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [int]$LogRetentionDays = 30,
    [string]$WebhookUrl
)

$ErrorActionPreference = 'Continue'
$logDir = Join-Path $RepoRoot 'backups\logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$logFile = Join-Path $logDir ("restore-drill-" + (Get-Date -Format 'yyyyMMdd') + ".log")
$script = Join-Path $PSScriptRoot 'db-backup.ps1'

if (-not $WebhookUrl) {
    $envFile = Join-Path $RepoRoot 'backend\.env'
    if (Test-Path $envFile) {
        $line = Get-Content $envFile | Where-Object { $_ -match '^\s*OPS_ALERT_WEBHOOK\s*=' } | Select-Object -Last 1
        if ($line) { $WebhookUrl = ($line -split '=', 2)[1].Trim().Trim('"').Trim("'") }
    }
}

$output = & pwsh -NoProfile -File $script -RepoRoot $RepoRoot -Verify 2>&1 | Out-String
$code = $LASTEXITCODE
$stamp = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
Add-Content -Path $logFile -Value ("[{0}] exit={1}`n{2}`n" -f $stamp, $code, $output) -Encoding UTF8

if ($code -ne 0 -and $WebhookUrl) {
    $tail = if ($output.Length -gt 1500) { $output.Substring($output.Length - 1500) } else { $output }
    $body = @{ text = "[qqai restore-drill] $stamp exit=$code`n$tail" } | ConvertTo-Json -Depth 4
    try {
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 10 | Out-Null
        Add-Content -Path $logFile -Value "[$stamp] 已发送告警 webhook" -Encoding UTF8
    } catch {
        Add-Content -Path $logFile -Value "[$stamp] webhook 发送失败: $($_.Exception.Message)" -Encoding UTF8
    }
}

Get-ChildItem -Path $logDir -Filter 'restore-drill-*.log' -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue

exit $code
