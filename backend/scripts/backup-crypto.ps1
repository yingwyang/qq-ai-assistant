#!/usr/bin/env pwsh
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Encrypt', 'Decrypt', 'Inspect')][string]$Action,
    [Parameter(Mandatory)][string]$InputFile,
    [string]$OutputFile,
    [string]$KeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force

switch ($Action) {
    'Encrypt' {
        if (-not $OutputFile) { $OutputFile = $InputFile + '.qqbak' }
        if ((Test-Path -LiteralPath $OutputFile) -and -not $Force) { throw "Output already exists: $OutputFile" }
        Protect-QqaiBackupFile -InputFile $InputFile -OutputFile $OutputFile -KeyFile $KeyFile | ConvertTo-Json -Depth 4
    }
    'Decrypt' {
        if (-not $OutputFile) { throw 'Decrypt requires -OutputFile' }
        Unprotect-QqaiBackupFile -InputFile $InputFile -OutputFile $OutputFile -KeyFile $KeyFile -Force:$Force | ConvertTo-Json -Depth 4
    }
    'Inspect' {
        $result = Test-QqaiBackupFile -InputFile $InputFile -KeyFile $KeyFile
        $result | ConvertTo-Json -Depth 4
        if (-not $result.hmacValid) { exit 2 }
    }
}
