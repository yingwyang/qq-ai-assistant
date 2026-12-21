[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [string]$Collection = 'qqai_messages_v1_512_cosine',
    [int]$DriftThreshold = 200
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (-not $EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
$now = Get-Date
$errors = [System.Collections.Generic.List[string]]::new()

function Read-DotEnv([string]$path) {
    $map = @{}
    if (-not (Test-Path -LiteralPath $path)) { return $map }
    foreach ($line in Get-Content -LiteralPath $path -Encoding UTF8) {
        if ($line -match '^\s*#' -or $line -notmatch '^\s*([A-Za-z0-9_]+)\s*=\s*(.*)$') { continue }
        $value = $matches[2].Trim()
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        $map[$matches[1]] = $value
    }
    return $map
}

$backendEnv = Read-DotEnv $EnvFile
$qdrantEnv = Read-DotEnv (Join-Path $RuntimeDir 'qdrant.env')
$model = if ($backendEnv['KB_EMBEDDING_MODEL']) { $backendEnv['KB_EMBEDDING_MODEL'] } else { 'BAAI/bge-small-zh-v1.5' }
$dim = if ($backendEnv['KB_EMBEDDING_DIM']) { [int]$backendEnv['KB_EMBEDDING_DIM'] } else { 512 }

$qdrantHealthy = $false
$qdrantCount = -1
try {
    & (Join-Path $PSScriptRoot 'ensure-qdrant.ps1') -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot | Out-Null
    try {
        $health = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
        $qdrantHealthy = $health.StatusCode -eq 200
    } catch {
        $status = 0
        try { $status = [int]$_.Exception.Response.StatusCode } catch { }
        $errors.Add("Qdrant healthz failed: HTTP $status $($_.Exception.Message)")
    }
    if ($qdrantEnv['QDRANT_API_KEY']) {
        $info = Invoke-RestMethod "http://127.0.0.1:6333/collections/$Collection" `
            -Headers @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] } -TimeoutSec 15
        $qdrantCount = [int64]$info.result.points_count
    } else {
        $errors.Add('QDRANT_API_KEY missing')
    }
} catch {
    $errors.Add("Qdrant: $($_.Exception.Message)")
}

$mysqlExe = 'D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe'
if (-not (Test-Path -LiteralPath $mysqlExe)) {
    $mysqlExe = (Get-Command mysql.exe -ErrorAction SilentlyContinue).Source
}
$dbUser = if ($backendEnv['DB_USERNAME']) { $backendEnv['DB_USERNAME'] } else { 'root' }
$mysqlCount = -1
$syncBacklog = -1
$syncFailed = -1
$staleEmbeddings = -1
if ($mysqlExe -and $backendEnv['DB_PASSWORD'] -ne $null) {
    $oldPassword = $env:MYSQL_PWD
    $env:MYSQL_PWD = $backendEnv['DB_PASSWORD']
    try {
        $sql = @"
SELECT COUNT(*) FROM message_embedding e JOIN messages m ON m.id=e.message_id
 WHERE m.deleted=0 AND m.recalled=0 AND m.archived=0 AND e.model='$model' AND e.dim=$dim;
SELECT COUNT(*) FROM kb_vector_sync WHERE status IN ('PENDING','DELETE_PENDING','PROCESSING','FAILED');
SELECT COUNT(*) FROM kb_vector_sync WHERE status='FAILED';
SELECT COUNT(*) FROM message_embedding e LEFT JOIN messages m ON m.id=e.message_id
 WHERE m.id IS NULL OR m.deleted=1 OR m.recalled=1 OR m.archived=1;
"@
        $rows = & $mysqlExe --host=127.0.0.1 "--user=$dbUser" -N -B qq_chat -e $sql
        if ($LASTEXITCODE -ne 0) { throw 'mysql query failed' }
        $lines = @($rows | Where-Object { $_ -match '^\d+$' })
        if ($lines.Count -ge 4) {
            $mysqlCount = [int64]$lines[0]
            $syncBacklog = [int64]$lines[1]
            $syncFailed = [int64]$lines[2]
            $staleEmbeddings = [int64]$lines[3]
        } else {
            throw "unexpected mysql output: $($rows -join ' | ')"
        }
    } catch {
        $errors.Add("MySQL: $($_.Exception.Message)")
    } finally {
        if ($null -eq $oldPassword) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $oldPassword }
    }
} else {
    $errors.Add('MySQL client or password configuration missing')
}

$latestSnapshot = $null
$snapshotAgeHours = $null
$snapshotDir = Join-Path $RuntimeDir 'snapshots-export'
if (Test-Path -LiteralPath $snapshotDir) {
    $latestSnapshot = Get-ChildItem -LiteralPath $snapshotDir -Filter '*.snapshot' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($latestSnapshot) {
        $snapshotAgeHours = [Math]::Round(($now - $latestSnapshot.LastWriteTime).TotalHours, 2)
    }
}
if (-not $latestSnapshot) { $errors.Add('No exported Qdrant snapshot found') }
elseif ($snapshotAgeHours -gt 36) { $errors.Add("Latest snapshot is stale: $snapshotAgeHours hours") }

$drift = if ($mysqlCount -ge 0 -and $qdrantCount -ge 0) { $qdrantCount - $mysqlCount } else { $null }
if ($null -ne $drift -and [Math]::Abs($drift) -gt $DriftThreshold) {
    $errors.Add("Capacity drift $drift exceeds threshold $DriftThreshold")
}
if ($syncFailed -gt 0) { $errors.Add("Outbox has $syncFailed failed tasks") }
if ($staleEmbeddings -gt 0) { $errors.Add("MySQL has $staleEmbeddings stale embeddings") }
if ($syncBacklog -gt 100) { $errors.Add("Outbox backlog is $syncBacklog") }

$record = [ordered]@{
    checkedAt = $now.ToString('o')
    healthy = $errors.Count -eq 0
    qdrantHealthy = $qdrantHealthy
    mysqlCount = $mysqlCount
    qdrantCount = $qdrantCount
    drift = $drift
    driftThreshold = $DriftThreshold
    syncBacklog = $syncBacklog
    syncFailed = $syncFailed
    staleEmbeddings = $staleEmbeddings
    latestSnapshot = if ($latestSnapshot) { $latestSnapshot.Name } else { $null }
    snapshotAgeHours = $snapshotAgeHours
    errors = @($errors)
}

$evidenceDir = Join-Path $RuntimeDir 'stability'
New-Item -ItemType Directory -Path $evidenceDir -Force | Out-Null
$fileName = "stability-$($now.ToString('yyyy-MM-dd-HHmmss')).json"
$record | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $evidenceDir $fileName) -Encoding UTF8
$record | ConvertTo-Json -Compress -Depth 4 | Add-Content -LiteralPath (Join-Path $evidenceDir 'stability-log.jsonl') -Encoding UTF8
$record | ConvertTo-Json -Depth 4
if (-not $record.healthy) { exit 1 }
