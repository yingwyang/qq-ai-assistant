#!/usr/bin/env pwsh
# 媒体与运行时配置备份：把 backend/uploads、backend/data 增量镜像到 backups/ 下。
#
# 用法：pwsh backend/scripts/backup-media.ps1
# 说明：robocopy /MIR 是镜像（删除目标端多余文件），保留单份当前状态；上传的媒体为不可变文件，
#       不做多版本。数据库仍由 db-backup.ps1 做多份时间点备份。
#
# 退出码：0 成功；1 失败（robocopy 返回 >= 8）。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$MediaOutDir,
    [string]$DataOutDir,
    [string]$LogDir
)

$ErrorActionPreference = 'Stop'

if (-not $MediaOutDir) { $MediaOutDir = Join-Path $RepoRoot 'backups\media' }
if (-not $DataOutDir) { $DataOutDir = Join-Path $RepoRoot 'backups\data' }
if (-not $LogDir) { $LogDir = Join-Path $RepoRoot 'backups\logs' }
New-Item -ItemType Directory -Force -Path $MediaOutDir, $DataOutDir, $LogDir | Out-Null

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$logFile = Join-Path $LogDir "media-backup-$stamp.log"

$robocopy = Join-Path $env:SystemRoot 'System32\robocopy.exe'
if (-not (Test-Path $robocopy)) { throw "找不到 robocopy：$robocopy" }

function Invoke-Mirror {
    param([string]$Name, [string]$Source, [string]$Dest)
    if (-not (Test-Path $Source)) {
        Add-Content -Path $logFile -Value "[$Name] 源目录不存在，跳过：$Source"
        Write-Host "[$Name] 源目录不存在，跳过"
        return 0
    }
    & $robocopy $Source $Dest /MIR /R:2 /W:5 /NP /NFL /NDL /NJH /NJS /NC /NS /LOG+:$logFile | Out-Null
    $code = $LASTEXITCODE
    if ($code -ge 8) {
        Write-Host "[$Name] robocopy 失败，退出码 $code（详见 $logFile）" -ForegroundColor Red
        return 1
    }
    $stat = Get-ChildItem -Path $Dest -Recurse -File -ErrorAction SilentlyContinue |
        Measure-Object -Property Length -Sum
    $sumBytes = if ($stat.Sum) { $stat.Sum } else { 0 }
    $sizeMb = [math]::Round($sumBytes / 1MB, 1)
    Write-Host ("[$Name] 镜像完成：{0} 个文件，{1} MB（robocopy={2}）" -f $stat.Count, $sizeMb, $code)
    Add-Content -Path $logFile -Value "[$Name] 镜像完成：$($stat.Count) 个文件，$sizeMb MB，robocopy=$code"
    return 0
}

$failed = 0
$failed += Invoke-Mirror -Name 'uploads' -Source (Join-Path $RepoRoot 'backend\uploads') -Dest $MediaOutDir
$failed += Invoke-Mirror -Name 'data' -Source (Join-Path $RepoRoot 'backend\data') -Dest $DataOutDir

$freeGb = [math]::Round((Get-PSDrive (Split-Path $RepoRoot -Qualifier).TrimEnd(':')).Free / 1GB, 1)
Write-Host "[media-backup] 完成，失败项=$failed，磁盘剩余 ${freeGb} GB，日志 $logFile"
if ($failed -gt 0) { exit 1 }
exit 0
