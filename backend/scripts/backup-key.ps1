#!/usr/bin/env pwsh
[CmdletBinding()]
param(
    [ValidateSet('Initialize', 'Fingerprint')][string]$Action = 'Fingerprint',
    [string]$KeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force

if ($Action -eq 'Initialize') {
    New-QqaiBackupKey -KeyFile $KeyFile -Force:$Force | ConvertTo-Json -Depth 4
} else {
    [pscustomobject]@{
        keyFile = [IO.Path]::GetFullPath($KeyFile)
        fingerprint = Get-QqaiBackupKeyFingerprint $KeyFile
    } | ConvertTo-Json -Depth 4
}
