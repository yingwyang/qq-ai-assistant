[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [ValidatePattern('^[a-zA-Z0-9_-]+$')][string]$Collection = 'qqai_messages_v1_512_cosine',
    [switch]$NoRestart,
    [string]$Container = 'qqai-qdrant',
    [int]$Keep = 7,
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [bool]$Encrypt = $true
)

$ErrorActionPreference = 'Stop'
# Leave evidence even if module loading, snapshot creation or export fails.
$attempt = Join-Path $RuntimeDir "snapshot-attempt-$Collection.txt"
[datetimeoffset]::Now.ToString('o') | Set-Content -LiteralPath $attempt -Encoding ascii
if ($PSVersionTable.PSVersion -lt [version]'7.2') { throw 'Encrypted backups require PowerShell 7.2 or later' }
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
Import-Module (Join-Path $RepoRoot 'backend\scripts\lib\BackupCrypto.psm1') -Force
if ($Encrypt -and -not (Test-Path -LiteralPath $BackupKeyFile)) { throw "Backup encryption key not found: $BackupKeyFile" }
$envFile = Join-Path $RuntimeDir 'qdrant.env'
if (-not (Test-Path -LiteralPath $envFile)) { throw "Missing $envFile" }
$apiKey = (Get-Content -LiteralPath $envFile | Where-Object { $_ -match '^QDRANT_API_KEY=' } |
    Select-Object -First 1).Substring('QDRANT_API_KEY='.Length)
if (-not $apiKey) { throw 'QDRANT_API_KEY is empty' }
$dockerExe = 'C:\Program Files\Docker\Docker\resources\bin\docker.exe'
if (-not (Test-Path -LiteralPath $dockerExe)) {
    $dockerExe = (Get-Command docker.exe -ErrorAction Stop).Source
}
if (-not $NoRestart) {
    & (Join-Path $PSScriptRoot 'ensure-qdrant.ps1') -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot | Out-Null
}

function Wait-QdrantHealthy {
    $deadline = (Get-Date).AddSeconds(90)
    do {
        Start-Sleep -Seconds 2
        try { $r = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5 }
        catch { $r = $null }
    } while (($null -eq $r -or $r.StatusCode -ne 200) -and (Get-Date) -lt $deadline)
    if ($null -eq $r -or $r.StatusCode -ne 200) { throw 'Qdrant did not become healthy' }
}

function New-Snapshot {
    try {
        $response = Invoke-WebRequest -Method Post -UseBasicParsing `
            -Uri "http://127.0.0.1:6333/collections/$Collection/snapshots?wait=true" `
            -Headers @{ 'api-key' = $apiKey }
        return [pscustomobject]@{ StatusCode = [int]$response.StatusCode; Content = $response.Content }
    } catch {
        $status = 0
        try { $status = [int]$_.Exception.Response.StatusCode } catch { }
        $body = ''
        try {
            $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
            $body = $reader.ReadToEnd()
        } catch { }
        return [pscustomobject]@{ StatusCode = $status; Content = $body }
    }
}

$response = New-Snapshot
if ($response.StatusCode -ge 500 -and -not $NoRestart) {
    Write-Warning 'Snapshot returned 5xx; restarting Qdrant and retrying once'
    & $dockerExe restart $Container | Out-Null
    Wait-QdrantHealthy
    $response = New-Snapshot
}
if ($response.StatusCode -ne 200) {
    throw "Snapshot failed: HTTP $($response.StatusCode) $($response.Content)"
}
$snapshot = ($response.Content | ConvertFrom-Json).result

$export = Join-Path $RuntimeDir 'snapshots-export'
New-Item -ItemType Directory -Path $export -Force | Out-Null
$target = Join-Path $export $snapshot.name
& $dockerExe cp "${Container}:/qdrant/snapshots/$Collection/$($snapshot.name)" $target | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'docker cp failed' }

$file = Get-Item -LiteralPath $target
$hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
if ($snapshot.checksum -and $hash -ne $snapshot.checksum) {
    throw "Snapshot checksum mismatch: file=$hash api=$($snapshot.checksum)"
}

$collectionInfo = Invoke-RestMethod -Uri "http://127.0.0.1:6333/collections/$Collection" `
    -Headers @{ 'api-key' = $apiKey }
$encryptedFile = $null
$encryptedHash = $null
$encryptedBytes = $null
$encryptedKeyFingerprint = $null
if ($Encrypt) {
    $encryptedFile = "$($file.FullName).qqbak"
    $encrypted = Protect-QqaiBackupFile -InputFile $file.FullName -OutputFile $encryptedFile -KeyFile $BackupKeyFile
    $inspect = Test-QqaiBackupFile -InputFile $encryptedFile -KeyFile $BackupKeyFile
    if (-not $inspect.hmacValid) { throw 'Qdrant encrypted snapshot HMAC verification failed' }
    $encryptedHash = $encrypted.sha256
    $encryptedBytes = $encrypted.encryptedBytes
    $encryptedKeyFingerprint = $encrypted.keyFingerprint
    "$encryptedHash  $(Split-Path $encryptedFile -Leaf)" | Set-Content -LiteralPath "$encryptedFile.sha256" -Encoding ascii
}
$manifest = [ordered]@{
    createdAt = (Get-Date).ToString('o')
    collection = $Collection
    points = $collectionInfo.result.points_count
    snapshot = $snapshot.name
    bytes = $file.Length
    sha256 = $hash
    encrypted = [bool]$Encrypt
    encryptedSnapshot = if ($encryptedFile) { Split-Path $encryptedFile -Leaf } else { $null }
    encryptedBytes = $encryptedBytes
    encryptedSha256 = $encryptedHash
    encryptionKeyFingerprint = $encryptedKeyFingerprint
}
$manifest | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $export "snapshot-$($snapshot.name).manifest.json") -Encoding UTF8

$retention = Get-ChildItem -LiteralPath $export -Filter "$Collection-*.snapshot" -File |
    Sort-Object LastWriteTime -Descending | Select-Object -Skip ([Math]::Max(1, $Keep))
foreach ($old in $retention) {
    if (-not $old.FullName.StartsWith((Resolve-Path -LiteralPath $export).Path, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Unsafe retention path: $($old.FullName)"
    }
    if (-not (Test-Path -LiteralPath ($old.FullName + '.qqbak'))) {
        Write-Host "Preserving pre-encryption snapshot: $($old.Name)"
        continue
    }
    Remove-Item -LiteralPath $old.FullName -Force
    $oldManifest = Join-Path $export "snapshot-$($old.Name).manifest.json"
    if (Test-Path -LiteralPath $oldManifest) { Remove-Item -LiteralPath $oldManifest -Force }
    Remove-Item -LiteralPath ($old.FullName + '.qqbak') -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath ($old.FullName + '.qqbak.sha256') -Force -ErrorAction SilentlyContinue
}

[pscustomobject]@{
    snapshot = $snapshot.name
    points = $collectionInfo.result.points_count
    bytes = $file.Length
    sha256 = $hash
    encryptedSnapshot = if ($encryptedFile) { Split-Path $encryptedFile -Leaf } else { $null }
    encryptedSha256 = $encryptedHash
    exportedTo = $file.FullName
} | Format-List
