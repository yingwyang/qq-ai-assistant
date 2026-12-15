#!/usr/bin/env pwsh
# 注册 qq-ai-assistant 的 Windows 计划任务（幂等，重复执行会覆盖同名任务）。
#
# 任务：
#   qqai-db-backup       每日 03:30   db-backup.ps1 -Keep 14
#   qqai-media-backup    每日 03:50   backup-media.ps1
#   qqai-restore-drill   每周日 04:30 db-backup.ps1 -Verify
#   qqai-healthcheck     每 10 分钟   run-healthcheck.ps1（输出写 backups/logs/health-*.log）
#
# 用法：pwsh backend/scripts/install-scheduled-tasks.ps1
# 注意：任务以当前用户交互式登录身份运行（不需要保存密码）；需要用户处于登录状态。

[CmdletBinding()]
param(
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$pwsh = (Get-Command pwsh).Source
$scripts = Join-Path $repo 'backend\scripts'
$userId = "$env:USERDOMAIN\$env:USERNAME"
# 直接用 pwsh.exe 注册到 Interactive 计划任务时，每 10 分钟的健康检查会弹出一个控制台窗口再消失；
# 统一用 wscript + run-hidden.vbs 包一层，进程全程无窗口（与 qqai-watchdog 一致）。
$vbs = Join-Path $repo 'qqai-launcher\run-hidden.vbs'
if (-not (Test-Path $vbs)) { throw "找不到无窗口启动器: $vbs" }
$wscript = Join-Path $env:SystemRoot 'System32\wscript.exe'

$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries -MultipleInstances IgnoreNew -Hidden
$principal = New-ScheduledTaskPrincipal -UserId $userId -LogonType Interactive -RunLevel Limited

$tasks = @(
    @{
        Name = 'qqai-db-backup'
        Action = "-NoProfile -ExecutionPolicy Bypass -File `"$scripts\db-backup.ps1`" -Keep 14"
        Trigger = (New-ScheduledTaskTrigger -Daily -At 03:30)
        Description = '每日数据库备份（保留 14 份，SHA-256）'
    },
    @{
        Name = 'qqai-media-backup'
        Action = "-NoProfile -ExecutionPolicy Bypass -File `"$scripts\backup-media.ps1`""
        Trigger = (New-ScheduledTaskTrigger -Daily -At 03:50)
        Description = '每日媒体/配置增量镜像（robocopy /MIR）'
    },
    @{
        Name = 'qqai-restore-drill'
        Action = "-NoProfile -ExecutionPolicy Bypass -File `"$scripts\run-restore-drill.ps1`""
        Trigger = (New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At 04:30)
        Description = '每周恢复演练：备份后恢复到临时库并逐表核对行数，失败发 webhook'
    },
    @{
        Name = 'qqai-redis-backup'
        Action = "-NoProfile -ExecutionPolicy Bypass -File `"$scripts\backup-redis.ps1`""
        Trigger = (New-ScheduledTaskTrigger -Daily -At 04:10)
        Description = '每日 Redis 快照备份（redis-cli --rdb，保留 14 份，SHA-256）'
    },
    @{
        Name = 'qqai-healthcheck'
        Action = "-NoProfile -ExecutionPolicy Bypass -File `"$scripts\run-healthcheck.ps1`""
        Trigger = (New-ScheduledTaskTrigger -Once -At ((Get-Date).AddMinutes(2)) `
                -RepetitionInterval (New-TimeSpan -Minutes 10) `
                -RepetitionDuration (New-TimeSpan -Days 3650))
        Description = '每 10 分钟健康检查（后端/队列/DLQ/RAG pending/sidecar/磁盘）'
    }
)

$failed = 0
foreach ($t in $tasks) {
    try {
        # 计划任务直接执行 wscript.exe，再由 run-hidden.vbs 以隐藏窗口启动 pwsh
        $argLine = "//nologo //B `"$vbs`" `"$pwsh`" $($t.Action)"
        $action = New-ScheduledTaskAction -Execute $wscript -Argument $argLine
        Register-ScheduledTask -TaskName $t.Name -Action $action -Trigger $t.Trigger `
            -Settings $settings -Principal $principal -Description $t.Description -Force:$true | Out-Null
        Write-Host "[task] 已注册 $($t.Name)"
    } catch {
        $failed++
        Write-Host "[task] 注册失败 $($t.Name): $($_.Exception.Message)" -ForegroundColor Red
    }
}

if ($failed -eq 0) {
    Write-Host ''
    Get-ScheduledTask -TaskName 'qqai-*' | ForEach-Object {
        $info = Get-ScheduledTaskInfo -TaskName $_.TaskName
        "{0,-20} {1,-8} next={2}" -f $_.TaskName, $_.State, $info.NextRunTime
    }
}

if ($failed -gt 0) { exit 1 }
exit 0
