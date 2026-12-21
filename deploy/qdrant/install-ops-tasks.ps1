#Requires -Version 7.2
[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path,
    [string]$BackupAt = '04:15',
    [string]$StabilityAt = '04:45',
    [datetime]$P4CheckStart = '2027-01-04T17:10:00',
    [string]$PowerShellPath = '',
    [switch]$UpdateActionsOnly
)
$ErrorActionPreference = 'Stop'
if (!$PowerShellPath) {
    # Avoid pinning an IDE's private, versioned runtime in long-lived scheduled tasks.
    $PowerShellPath = @("$env:ProgramFiles\PowerShell\7\pwsh.exe",
        "$env:LOCALAPPDATA\Microsoft\WindowsApps\pwsh.exe", (Get-Command pwsh.exe).Source) |
        Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
}
& $PowerShellPath -NoProfile -NonInteractive -Command 'if ($PSVersionTable.PSVersion -lt [version]"7.2") { exit 1 }'
if ($LASTEXITCODE) { throw 'PowerShell 7.2 or later is required' }
$vbs = (Get-Item -LiteralPath "$RepoRoot\qqai-launcher\run-hidden.vbs").FullName
$wscript = (Get-Item -LiteralPath "$env:SystemRoot\System32\wscript.exe").FullName
$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited

function Register-QqaiTask([string]$Name, [string]$Description, [string]$Script, [datetime]$At, [string]$Options) {
    $path = (Get-Item -LiteralPath (Join-Path $PSScriptRoot $Script)).FullName
    $arguments = "//nologo //B `"$vbs`" `"$PowerShellPath`" -NoProfile -NonInteractive -ExecutionPolicy Bypass " +
        "-File `"$path`" -RuntimeDir `"$RuntimeDir`" -RepoRoot `"$RepoRoot`" $Options"
    $action = New-ScheduledTaskAction -Execute $wscript -Argument $arguments -WorkingDirectory $RepoRoot
    if ($UpdateActionsOnly) {
        $existing = Get-ScheduledTask -TaskName $Name -TaskPath '\'
        if ($existing.Actions.WorkingDirectory -ne $RepoRoot) { throw "Unexpected working directory for $Name" }
        Set-ScheduledTask -TaskName $Name -TaskPath '\' -Action $action | Out-Null
    } else {
        $trigger = New-ScheduledTaskTrigger -Daily -At $At
        $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
            -ExecutionTimeLimit (New-TimeSpan -Hours 2) -Hidden
        Register-ScheduledTask -TaskName $Name -Description $Description -Action $action -Trigger $trigger `
            -Principal $principal -Settings $settings -Force | Out-Null
    }
    Get-ScheduledTask -TaskName $Name | Select-Object TaskName, State
}

Register-QqaiTask 'QQAI-Qdrant-Backup' 'Daily Qdrant snapshot, export, checksum and retention' `
    'backup-snapshot.ps1' $BackupAt
Register-QqaiTask 'QQAI-Qdrant-Stability' 'Daily MySQL/Qdrant and P4 evidence audit' `
    'p4-readiness.ps1' $StabilityAt '-Daily'
Register-QqaiTask 'QQAI-Qdrant-P4-Readiness' 'Read-only P4 retirement gate after the stability window' `
    'p4-readiness.ps1' $P4CheckStart '-RequiredDays 14'

Write-Output "Tasks configured for $user using $PowerShellPath (interactive login required)."
