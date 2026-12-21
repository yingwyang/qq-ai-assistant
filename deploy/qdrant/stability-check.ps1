#Requires -Version 7.2
[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [ValidatePattern('^[a-zA-Z0-9_-]+$')][string]$Collection = 'qqai_messages_v1_512_cosine',
    [int]$DriftThreshold = 200,
    [switch]$PassThru
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (!$EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
. (Join-Path $PSScriptRoot 'P4Evidence.ps1')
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
$aliasTarget = $null
if ($backendEnv['KB_QDRANT_ENABLED'] -ne 'true' -or $backendEnv['KB_QDRANT_MODE'] -ne 'qdrant' -or
    $backendEnv['KB_QDRANT_COLLECTION'] -cne 'qqai_messages_current') {
    $errors.Add('Expected active Qdrant mode with alias qqai_messages_current')
}
try {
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
        $headers = @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] }
        if ($info.result.status -ne 'green' -or $info.result.config.params.vectors.size -ne $dim) {
            $errors.Add('Unexpected Qdrant collection health or dimension')
        }
        $aliases = Invoke-RestMethod 'http://127.0.0.1:6333/aliases' -Headers $headers -TimeoutSec 10
        $aliasTarget = ($aliases.result.aliases | Where-Object alias_name -CEQ 'qqai_messages_current').collection_name
        if ($aliasTarget -cne $Collection) { $errors.Add('Unexpected Qdrant alias target') }
        # points_count is an estimate. The count endpoint performs a read-only exact count.
        $count = Invoke-RestMethod "http://127.0.0.1:6333/collections/$Collection/points/count" `
            -Headers $headers -Method Post -ContentType 'application/json' -Body '{"exact":true}' -TimeoutSec 30
        if ($null -eq $count.result.count) { throw 'Qdrant count missing' }
        $qdrantCount = [int64]$count.result.count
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
$modelMismatch = -1
if ($mysqlExe -and $backendEnv['DB_PASSWORD'] -ne $null) {
    $oldPassword = $env:MYSQL_PWD
    $env:MYSQL_PWD = $backendEnv['DB_PASSWORD']
    try {
        if ($model -notmatch '^[a-zA-Z0-9_./@:-]+$') { throw 'Unexpected embedding model name' }
        $sql = @"
SELECT COUNT(*) FROM message_embedding e JOIN messages m ON m.id=e.message_id
 WHERE m.deleted=0 AND m.recalled=0 AND m.archived=0 AND e.model='$model' AND e.dim=$dim;
SELECT COUNT(*) FROM kb_vector_sync WHERE status IN ('PENDING','DELETE_PENDING','PROCESSING','FAILED');
SELECT COUNT(*) FROM kb_vector_sync WHERE status='FAILED';
SELECT COUNT(*) FROM message_embedding e LEFT JOIN messages m ON m.id=e.message_id
 WHERE m.id IS NULL OR m.deleted=1 OR m.recalled=1 OR m.archived=1;
SELECT COUNT(*) FROM message_embedding WHERE model<>'$model' OR dim<>$dim;
"@
        $rows = & $mysqlExe --host=127.0.0.1 "--user=$dbUser" -N -B qq_chat -e $sql
        if ($LASTEXITCODE -ne 0) { throw 'mysql query failed' }
        $lines = @($rows | Where-Object { $_ -match '^\d+$' })
        if ($lines.Count -eq 5) {
            $mysqlCount = [int64]$lines[0]
            $syncBacklog = [int64]$lines[1]
            $syncFailed = [int64]$lines[2]
            $staleEmbeddings = [int64]$lines[3]
            $modelMismatch = [int64]$lines[4]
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
try {
    $latestSnapshot = Get-P4Snapshot $RuntimeDir $Collection ([datetimeoffset]::Now)
    $snapshotAgeHours = $latestSnapshot.age
} catch { $errors.Add("Snapshot: $($_.Exception.Message)") }
if (!$qdrantHealthy) { $errors.Add('Qdrant health check failed') }
if ($mysqlCount -le 0 -or $qdrantCount -le 0) { $errors.Add('Empty or missing vector counts') }
if ($modelMismatch -gt 0) { $errors.Add("Wrong model or dimension: $modelMismatch") }

$drift = if ($mysqlCount -ge 0 -and $qdrantCount -ge 0) { $qdrantCount - $mysqlCount } else { $null }
if ($null -ne $drift -and [Math]::Abs($drift) -gt $DriftThreshold) {
    $errors.Add("Capacity drift $drift exceeds threshold $DriftThreshold")
}
if ($syncFailed -gt 0) { $errors.Add("Outbox has $syncFailed failed tasks") }
if ($staleEmbeddings -gt 0) { $errors.Add("MySQL has $staleEmbeddings stale embeddings") }
if ($syncBacklog -gt 0) { $errors.Add("Outbox backlog is $syncBacklog") }

$now = [datetimeoffset]::Now
$record = [ordered]@{
    checkedAt = $now.ToString('o')
    healthy = $errors.Count -eq 0
    qdrantHealthy = $qdrantHealthy
    aliasTarget = $aliasTarget
    modelMismatch = $modelMismatch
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
$fileName = "stability-$($now.ToString('yyyy-MM-dd-HHmmss-fffffff')).json"
Write-P4Json $record (Join-Path $evidenceDir $fileName)
$record | ConvertTo-Json -Compress -Depth 4 | Add-Content -LiteralPath (Join-Path $evidenceDir 'stability-log.jsonl') -Encoding UTF8
if ($PassThru) { return $record }
$record | ConvertTo-Json -Depth 4
if (-not $record.healthy) { exit 1 }
exit 0
