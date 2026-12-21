#!/usr/bin/env pwsh
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force

$root = Join-Path $env:TEMP ('qqai-backup-crypto-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root | Out-Null
try {
    $keyFile = Join-Path $root 'keys\backup.key'
    $key = New-QqaiBackupKey -KeyFile $keyFile
    if ($key.bytes -ne 32 -or $key.fingerprint.Length -ne 64) { throw 'Unexpected key metadata' }

    $plain = Join-Path $root 'payload.bin'
    $payload = [Security.Cryptography.RandomNumberGenerator]::GetBytes(2MB)
    [IO.File]::WriteAllBytes($plain, $payload)
    $plainHash = (Get-FileHash -LiteralPath $plain -Algorithm SHA256).Hash

    $encrypted = Protect-QqaiBackupFile -InputFile $plain -OutputFile "$plain.qqbak" -KeyFile $keyFile
    $inspect = Test-QqaiBackupFile -InputFile $encrypted.outputFile -KeyFile $keyFile
    if (-not $inspect.hmacValid) { throw 'HMAC was not valid after encryption' }

    $restored = Join-Path $root 'restored.bin'
    $null = Unprotect-QqaiBackupFile -InputFile $encrypted.outputFile -OutputFile $restored -KeyFile $keyFile
    $restoredHash = (Get-FileHash -LiteralPath $restored -Algorithm SHA256).Hash
    if ($restoredHash -ne $plainHash) { throw 'Round-trip plaintext hash mismatch' }

    $tampered = Join-Path $root 'tampered.qqbak'
    Copy-Item -LiteralPath $encrypted.outputFile -Destination $tampered
    $bytes = [IO.File]::ReadAllBytes($tampered)
    $bytes[40] = $bytes[40] -bxor 1
    [IO.File]::WriteAllBytes($tampered, $bytes)
    $tamperRejected = $false
    try { $null = Test-QqaiBackupFile -InputFile $tampered -KeyFile $keyFile }
    catch { $tamperRejected = $true }
    if (-not $tamperRejected) {
        $tamperedInspect = Test-QqaiBackupFile -InputFile $tampered -KeyFile $keyFile
        if ($tamperedInspect.hmacValid) { throw 'Tampered backup passed HMAC verification' }
    }

    [pscustomobject]@{
        success = $true
        keyFingerprint = $key.fingerprint
        encryptedBytes = $encrypted.encryptedBytes
        roundTrip = 'ok'
        tamperRejected = $true
    } | Format-List
} finally {
    $tempRoot = [IO.Path]::GetFullPath($env:TEMP)
    $resolved = [IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force -ErrorAction SilentlyContinue
    }
}
