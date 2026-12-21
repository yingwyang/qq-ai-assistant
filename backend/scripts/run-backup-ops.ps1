#!/usr/bin/env pwsh
# Backup operations wrapper: replicate encrypted assets, run integrity inventory,
# append logs, and send the existing OPS_ALERT_WEBHOOK on failure. The weekly task
# adds -DeepEncryptedHash for media HMAC/SHA-256 and replica content verification.

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$QdrantRuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$ReplicaRoot = 'C:\QQAI-Backup-Replica',
    [int]$LogRetentionDays = 30,
    [switch]$DeepEncryptedHash,
    [string]$WebhookUrl
)

$ErrorActionPreference = 'Continue'
$logDir = Join-Path $RepoRoot 'backups\logs'
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
$logFile = Join-Path $logDir ("backup-ops-" + (Get-Date -Format 'yyyyMMdd') + '.log')

if (-not $WebhookUrl) {
    $envFile = Join-Path $RepoRoot 'backend\.env'
    if (Test-Path -LiteralPath $envFile) {
        $line = Get-Content -LiteralPath $envFile | Where-Object { $_ -match '^\s*OPS_ALERT_WEBHOOK\s*=' } | Select-Object -Last 1
        if ($line) { $WebhookUrl = ($line -split '=', 2)[1].Trim().Trim('"').Trim("'") }
    }
}

$stamp = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
$outputs = [System.Collections.Generic.List[string]]::new()
$codes = @{}

$replicaArgs = @('-NoProfile', '-File', (Join-Path $PSScriptRoot 'backup-replica.ps1'),
    '-RepoRoot', $RepoRoot, '-QdrantRuntimeDir', $QdrantRuntimeDir, '-TargetRoot', $ReplicaRoot)
if ($DeepEncryptedHash) { $replicaArgs += '-VerifyExistingHash' }
$replicaOutput = & pwsh @replicaArgs 2>&1 | Out-String
$codes['replica'] = $LASTEXITCODE
$outputs.Add("[replica] exit=$($codes['replica'])`n$replicaOutput")

$inventoryArgs = @('-NoProfile', '-File', (Join-Path $PSScriptRoot 'backup-inventory.ps1'),
    '-RepoRoot', $RepoRoot, '-QdrantRuntimeDir', $QdrantRuntimeDir, '-ReplicaRoot', $ReplicaRoot)
if ($DeepEncryptedHash) { $inventoryArgs += '-DeepEncryptedHash' }
$inventoryOutput = & pwsh @inventoryArgs 2>&1 | Out-String
$codes['inventory'] = $LASTEXITCODE
$outputs.Add("[inventory] exit=$($codes['inventory'])`n$inventoryOutput")

$failedCodes = @($codes.Values | Where-Object { $_ -ne 0 })
$bodyText = ($outputs -join "`n---`n")
Add-Content -LiteralPath $logFile -Encoding UTF8 -Value ("[{0}] replica={1} inventory={2}`n{3}`n" -f
    $stamp, $codes['replica'], $codes['inventory'], $bodyText)

if ($failedCodes.Count -gt 0 -and $WebhookUrl) {
    $tail = if ($bodyText.Length -gt 3000) { $bodyText.Substring($bodyText.Length - 3000) } else { $bodyText }
    $body = @{ text = "[qqai backup-ops] $stamp replica=$($codes['replica']) inventory=$($codes['inventory'])`n$tail" } |
        ConvertTo-Json -Depth 4
    try {
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 10 | Out-Null
        Add-Content -LiteralPath $logFile -Encoding UTF8 -Value "[$stamp] 已发送告警 webhook"
    } catch {
        Add-Content -LiteralPath $logFile -Encoding UTF8 -Value "[$stamp] webhook 发送失败: $($_.Exception.Message)"
    }
}

Get-ChildItem -LiteralPath $logDir -Filter 'backup-ops-*.log' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue

$bodyText
if ($failedCodes.Count -gt 0) { exit 1 }
exit 0
