[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$Collection = 'qqai_messages_v1_512_cosine',
    [string]$Container = 'qqai-qdrant',
    [int]$Keep = 7
)

$ErrorActionPreference = 'Stop'
$envFile = Join-Path $RuntimeDir 'qdrant.env'
if (-not (Test-Path -LiteralPath $envFile)) { throw "Missing $envFile" }
$apiKey = (Get-Content -LiteralPath $envFile | Where-Object { $_ -match '^QDRANT_API_KEY=' } |
    Select-Object -First 1).Substring('QDRANT_API_KEY='.Length)
if (-not $apiKey) { throw 'QDRANT_API_KEY is empty' }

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
    Invoke-WebRequest -Method Post -UseBasicParsing -SkipHttpErrorCheck `
        -Uri "http://127.0.0.1:6333/collections/$Collection/snapshots?wait=true" `
        -Headers @{ 'api-key' = $apiKey }
}

$response = New-Snapshot
if ($response.StatusCode -ge 500) {
    Write-Warning 'Snapshot returned 5xx; restarting Qdrant and retrying once'
    docker restart $Container | Out-Null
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
docker cp "${Container}:/qdrant/snapshots/$Collection/$($snapshot.name)" $target | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'docker cp failed' }

$file = Get-Item -LiteralPath $target
$hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
if ($snapshot.checksum -and $hash -ne $snapshot.checksum) {
    throw "Snapshot checksum mismatch: file=$hash api=$($snapshot.checksum)"
}

$collectionInfo = Invoke-RestMethod -Uri "http://127.0.0.1:6333/collections/$Collection" `
    -Headers @{ 'api-key' = $apiKey }
$manifest = [ordered]@{
    createdAt = (Get-Date).ToString('o')
    collection = $Collection
    points = $collectionInfo.result.points_count
    snapshot = $snapshot.name
    bytes = $file.Length
    sha256 = $hash
}
$manifest | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $export "snapshot-$($snapshot.name).manifest.json") -Encoding UTF8

$retention = Get-ChildItem -LiteralPath $export -Filter "$Collection-*.snapshot" -File |
    Sort-Object LastWriteTime -Descending | Select-Object -Skip ([Math]::Max(1, $Keep))
foreach ($old in $retention) {
    if (-not $old.FullName.StartsWith((Resolve-Path -LiteralPath $export).Path, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Unsafe retention path: $($old.FullName)"
    }
    Remove-Item -LiteralPath $old.FullName -Force
    $oldManifest = Join-Path $export "snapshot-$($old.Name).manifest.json"
    if (Test-Path -LiteralPath $oldManifest) { Remove-Item -LiteralPath $oldManifest -Force }
}

[pscustomobject]@{
    snapshot = $snapshot.name
    points = $collectionInfo.result.points_count
    bytes = $file.Length
    sha256 = $hash
    exportedTo = $file.FullName
} | Format-List
