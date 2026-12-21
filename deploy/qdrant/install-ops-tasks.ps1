[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$BackupAt = '04:15',
    [string]$StabilityAt = '04:45',
    [datetime]$P4CheckStart = '2027-01-04T17:10:00'
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
$powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
if (-not (Test-Path -LiteralPath $powershell)) { throw "powershell.exe not found: $powershell" }
$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited

function Register-QqaiTask {
    param(
        [string]$Name,
        [string]$Description,
        [string]$Script,
        [string]$At
    )
    $arguments = "-NoProfile -ExecutionPolicy Bypass -File `"$Script`" -RuntimeDir `"$RuntimeDir`" -RepoRoot `"$RepoRoot`""
    $action = New-ScheduledTaskAction -Execute $powershell -Argument $arguments -WorkingDirectory $RepoRoot
    $trigger = New-ScheduledTaskTrigger -Daily -At $At
    $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
        -ExecutionTimeLimit (New-TimeSpan -Hours 2)
    Register-ScheduledTask -TaskName $Name -Description $Description -Action $action -Trigger $trigger `
        -Principal $principal -Settings $settings -Force | Out-Null
    Get-ScheduledTask -TaskName $Name | Select-Object TaskName, State
}

Register-QqaiTask -Name 'QQAI-Qdrant-Backup' -At $BackupAt `
    -Description 'Daily Qdrant snapshot, export, checksum and retention' `
    -Script (Join-Path $PSScriptRoot 'backup-snapshot.ps1')
Register-QqaiTask -Name 'QQAI-Qdrant-Stability' -At $StabilityAt `
    -Description 'Daily MySQL/Qdrant drift, Outbox and snapshot freshness check' `
    -Script (Join-Path $PSScriptRoot 'stability-check.ps1')

$p4Arguments = "-NoProfile -ExecutionPolicy Bypass -File `"$(Join-Path $PSScriptRoot 'p4-readiness.ps1')`" -RuntimeDir `"$RuntimeDir`" -RepoRoot `"$RepoRoot`" -RequiredDays 14"
$p4Action = New-ScheduledTaskAction -Execute $powershell -Argument $p4Arguments -WorkingDirectory $RepoRoot
$p4Trigger = New-ScheduledTaskTrigger -Daily -At $P4CheckStart
$p4Settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -ExecutionTimeLimit (New-TimeSpan -Hours 2)
Register-ScheduledTask -TaskName 'QQAI-Qdrant-P4-Readiness' `
    -Description 'Read-only P4 retirement gate after the stability window' `
    -Action $p4Action -Trigger $p4Trigger -Principal $principal -Settings $p4Settings -Force | Out-Null
Get-ScheduledTask -TaskName 'QQAI-Qdrant-P4-Readiness' | Select-Object TaskName, State

Write-Output "Tasks registered for $user (run only while this user is logged on)."
