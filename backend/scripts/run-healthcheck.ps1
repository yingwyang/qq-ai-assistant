#!/usr/bin/env pwsh
# 定时任务用的健康检查包装：把输出追加到 backups/logs/health-<yyyyMMdd>.log，并清理 14 天前日志。
# 退出码与 healthcheck.ps1 一致（0 正常，1 有 FAIL）。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [int]$LogRetentionDays = 14
)

$ErrorActionPreference = 'Continue'
$logDir = Join-Path $RepoRoot 'backups\logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$logFile = Join-Path $logDir ("health-" + (Get-Date -Format 'yyyyMMdd') + ".log")
$script = Join-Path $PSScriptRoot 'healthcheck.ps1'

$output = & pwsh -NoProfile -File $script 2>&1 | Out-String
$code = $LASTEXITCODE
$entry = "[{0}] exit={1}`n{2}`n" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $code, $output
Add-Content -Path $logFile -Value $entry -Encoding UTF8

Get-ChildItem -Path $logDir -Filter 'health-*.log' -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue

exit $code
