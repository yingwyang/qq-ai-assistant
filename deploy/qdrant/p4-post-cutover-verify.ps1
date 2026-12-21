[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [string]$BaselineFile = '',
    [string]$Collection = 'qqai_messages_v1_512_cosine',
    [int]$BackendPort = 8081,
    [int]$DriftThreshold = 0
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (-not $EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
if (-not $BaselineFile) { $BaselineFile = Join-Path $RuntimeDir 'p4-cutover-baseline.json' }

$blockers = [System.Collections.Generic.List[string]]::new()
$warnings = [System.Collections.Generic.List[string]]::new()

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

$dbEnv = Read-DotEnv $EnvFile
$qdrantEnv = Read-DotEnv (Join-Path $RuntimeDir 'qdrant.env')
if (-not $qdrantEnv['QDRANT_API_KEY']) { $blockers.Add('QDRANT_API_KEY missing') }

$baseline = if (Test-Path -LiteralPath $BaselineFile) {
    Get-Content -LiteralPath $BaselineFile -Raw | ConvertFrom-Json
} else { $null }
if (-not $baseline) {
    $blockers.Add("Cutover baseline missing: $BaselineFile")
} elseif (-not $baseline.readyForCutover) {
    $blockers.Add('Cutover baseline was not marked readyForCutover')
}

$model = if ($dbEnv['KB_EMBEDDING_MODEL']) { $dbEnv['KB_EMBEDDING_MODEL'] } else { 'BAAI/bge-small-zh-v1.5' }
$dim = if ($dbEnv['KB_EMBEDDING_DIM']) { [int]$dbEnv['KB_EMBEDDING_DIM'] } else { 512 }
$modelSql = $model.Replace("'", "''")

$mysqlExe = 'D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe'
if (-not (Test-Path -LiteralPath $mysqlExe)) {
    $mysqlExe = (Get-Command mysql.exe -ErrorAction SilentlyContinue).Source
}
$rowCount = $null
$chunkTextChars = $null
$vectorColumns = $null
$criticalColumns = $null
$backlog = $null
$syncFailed = $null
$v10Success = $null
$currentModelRows = $null
$tablespaceBytes = $null
if (-not $mysqlExe) {
    $blockers.Add('mysql.exe not found')
} elseif ($dbEnv['DB_PASSWORD'] -ne $null) {
    $dbUser = if ($dbEnv['DB_USERNAME']) { $dbEnv['DB_USERNAME'] } else { 'root' }
    $oldPassword = $env:MYSQL_PWD
    $env:MYSQL_PWD = $dbEnv['DB_PASSWORD']
    try {
        $rows = & $mysqlExe --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -N -B qq_chat -e @"
SELECT COUNT(*), COALESCE(SUM(CHAR_LENGTH(chunk_text)),0) FROM message_embedding;
SELECT COUNT(*) FROM information_schema.columns
 WHERE table_schema='qq_chat' AND table_name='message_embedding' AND column_name='vector';
SELECT COUNT(*) FROM information_schema.columns
 WHERE table_schema='qq_chat' AND table_name='message_embedding'
   AND column_name IN ('chunk_text','content_hash','model','dim','message_id','group_id');
SELECT COUNT(*) FROM kb_vector_sync
 WHERE status IN ('PENDING','DELETE_PENDING','PROCESSING','FAILED');
SELECT COUNT(*) FROM kb_vector_sync WHERE status='FAILED';
SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=1;
SELECT COUNT(*) FROM message_embedding e JOIN messages m ON m.id=e.message_id
 WHERE m.deleted=0 AND m.recalled=0 AND m.archived=0
   AND e.model='$modelSql' AND e.dim=$dim;
SELECT file_size FROM information_schema.innodb_tablespaces
 WHERE name='qq_chat/message_embedding';
"@
        if ($LASTEXITCODE -ne 0 -or $rows.Count -lt 8) { throw 'Post-cutover MySQL query failed' }
        $counts = $rows[0] -split "`t"
        $rowCount = [int64]$counts[0]
        $chunkTextChars = [int64]$counts[1]
        $vectorColumns = [int]$rows[1]
        $criticalColumns = [int]$rows[2]
        $backlog = [int64]$rows[3]
        $syncFailed = [int64]$rows[4]
        $v10Success = [int]$rows[5]
        $currentModelRows = [int64]$rows[6]
        $tablespaceBytes = [int64]$rows[7]
    } catch {
        $blockers.Add("Post-cutover MySQL verification failed: $($_.Exception.Message)")
    } finally {
        if ($null -eq $oldPassword) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
        else { $env:MYSQL_PWD = $oldPassword }
    }
} else {
    $blockers.Add('DB_PASSWORD missing from backend env')
}

if ($null -ne $baseline) {
    if ($null -ne $baseline.mysqlRows -and $rowCount -ne [int64]$baseline.mysqlRows) {
        $blockers.Add("Row count changed: before=$($baseline.mysqlRows) after=$rowCount")
    }
    if ($null -ne $baseline.chunkTextChars -and $chunkTextChars -ne [int64]$baseline.chunkTextChars) {
        $blockers.Add("Chunk text length changed: before=$($baseline.chunkTextChars) after=$chunkTextChars")
    }
}
if ($vectorColumns -ne 0) { $blockers.Add('message_embedding.vector still exists') }
if ($criticalColumns -ne 6) { $blockers.Add("Critical metadata columns are incomplete: $criticalColumns/6") }
if ($v10Success -ne 1) { $blockers.Add('Flyway V10 success record is missing') }
if ($backlog -ne 0) { $blockers.Add("Outbox backlog is $backlog") }
if ($syncFailed -ne 0) { $blockers.Add("Outbox failed tasks: $syncFailed") }

$qdrantHealthy = $false
$qdrantCount = $null
$aliasTarget = $null
try {
    $health = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
    $qdrantHealthy = $health.StatusCode -eq 200
    if ($qdrantEnv['QDRANT_API_KEY']) {
        $headers = @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] }
        $info = Invoke-RestMethod "http://127.0.0.1:6333/collections/$Collection" `
            -Headers $headers -TimeoutSec 15
        $qdrantCount = [int64]$info.result.points_count
        $aliases = Invoke-RestMethod 'http://127.0.0.1:6333/aliases' -Headers $headers -TimeoutSec 15
        $alias = $aliases.result.aliases | Where-Object { $_.alias_name -eq 'qqai_messages_current' } |
            Select-Object -First 1
        $aliasTarget = if ($alias) { $alias.collection_name } else { $null }
    }
} catch {
    $blockers.Add("Qdrant post-cutover verification failed: $($_.Exception.Message)")
}
if (-not $qdrantHealthy) { $blockers.Add('Qdrant health check failed') }
if ($aliasTarget -ne $Collection) { $blockers.Add("Alias qqai_messages_current points to $aliasTarget") }
if ($null -ne $currentModelRows -and $null -ne $qdrantCount) {
    $drift = $qdrantCount - $currentModelRows
    if ([Math]::Abs($drift) -gt $DriftThreshold) {
        $blockers.Add("Current-model count drift is $drift")
    }
}

$reconcileExit = $null
$reconcileTail = @()
$python = Join-Path $RuntimeDir '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $python)) {
    $python = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
}
if (-not $python) {
    $blockers.Add('Python runtime not found for group/account reconciliation')
} else {
    $importScript = Join-Path $PSScriptRoot 'import_mysql_vectors.py'
    $modelVersion = if ($dbEnv['KB_QDRANT_MODEL_VERSION']) {
        $dbEnv['KB_QDRANT_MODEL_VERSION']
    } else { 'BAAI/bge-small-zh-v1.5@354763b9b1357bc9' }
    $stdoutFile = Join-Path $env:TEMP "qqai-p4-reconcile-$PID-$([guid]::NewGuid().ToString('N')).out.log"
    $stderrFile = Join-Path $env:TEMP "qqai-p4-reconcile-$PID-$([guid]::NewGuid().ToString('N')).err.log"
    try {
        $process = Start-Process -FilePath $python -ArgumentList @(
            $importScript,
            '--repo-root', $RepoRoot,
            '--env-file', $EnvFile,
            '--runtime-dir', $RuntimeDir,
            '--collection', $Collection,
            '--model', $model,
            '--model-version', $modelVersion,
            '--dim', $dim,
            '--validate-only', '--validate-current'
        ) -WindowStyle Hidden -RedirectStandardOutput $stdoutFile -RedirectStandardError $stderrFile -PassThru -Wait
        $reconcileExit = $process.ExitCode
        $reconcileTail = @(
            @(Get-Content -LiteralPath $stdoutFile -ErrorAction SilentlyContinue)
            @(Get-Content -LiteralPath $stderrFile -ErrorAction SilentlyContinue)
        ) | Select-Object -Last 20
    } finally {
        Remove-Item -LiteralPath $stdoutFile,$stderrFile -Force -ErrorAction SilentlyContinue
    }
    if ($reconcileExit -ne 0) { $blockers.Add("Group/account reconciliation failed: exit=$reconcileExit") }
}

$backendStatus = $null
try {
    $health = Invoke-RestMethod "http://127.0.0.1:$BackendPort/api/system/health" -TimeoutSec 5
    $backendStatus = $health.data.status
} catch {
    $blockers.Add("Backend health failed: $($_.Exception.Message)")
}
if ($backendStatus -ne 'ok') { $blockers.Add("Backend status is $backendStatus") }

$report = [ordered]@{
    checkedAt = (Get-Date).ToString('o')
    passed = $blockers.Count -eq 0
    blockers = @($blockers)
    warnings = @($warnings)
    baselineFile = $BaselineFile
    mysqlRows = $rowCount
    chunkTextChars = $chunkTextChars
    vectorColumns = $vectorColumns
    criticalColumns = $criticalColumns
    flywayV10Success = $v10Success
    outboxBacklog = $backlog
    outboxFailed = $syncFailed
    currentModelRows = $currentModelRows
    qdrantHealthy = $qdrantHealthy
    qdrantPoints = $qdrantCount
    currentModelDrift = if ($null -ne $currentModelRows -and $null -ne $qdrantCount) { $qdrantCount - $currentModelRows } else { $null }
    aliasTarget = $aliasTarget
    tablespaceMiB = if ($null -ne $tablespaceBytes) { [Math]::Round($tablespaceBytes / 1MB, 2) } else { $null }
    reconcileExit = $reconcileExit
    reconcileTail = $reconcileTail
    backendStatus = $backendStatus
    note = 'Read-only post-cutover acceptance. It never changes MySQL or Qdrant data.'
}

$reportPath = Join-Path $RuntimeDir 'p4-post-cutover-latest.json'
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $reportPath -Encoding UTF8
$report | ConvertTo-Json -Depth 8
if (-not $report.passed) { exit 2 }
