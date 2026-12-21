[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$BackupAt = '04:15',
    [string]$StabilityAt = '04:45'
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

Write-Output "Tasks registered for $user (run only while this user is logged on)."
