#Requires -Version 7.2
[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [string]$P4Jar = '',
    [ValidatePattern('^[a-zA-Z0-9_-]+$')][string]$Collection = 'qqai_messages_v1_512_cosine',
    [ValidateRange(14,365)][int]$RequiredDays = 14,
    [switch]$CaptureBaseline,
    [int]$BackendPort = 8081,
    [double]$MinimumFreeDiskGB = 10
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/P4Artifact.ps1"
. "$PSScriptRoot/P4Evidence.ps1"
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (-not $EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
if (-not $P4Jar) {
    $P4Jar = Join-Path $RepoRoot 'backend\target\qq-ai-assistant-1.0-SNAPSHOT.jar'
}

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

$readinessScript = Join-Path $PSScriptRoot 'p4-readiness.ps1'
$readinessJson = & $readinessScript -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot -EnvFile $EnvFile `
    -RequiredDays $RequiredDays -Collection $Collection
$readinessExit = $LASTEXITCODE
$readiness = $readinessJson | ConvertFrom-Json
if ($readinessExit -ne 0 -or -not $readiness -or -not $readiness.readyForP4) {
    $blockers.Add('P4 readiness gate is not ready')
}

$migrationFile = Join-Path $RepoRoot 'backend\src\main\resources\db\migration\V10__retire_message_embedding_vector.sql'
$jarHash = $null
$drill = $null
try {
    $jarHash = Test-P4Artifact $RepoRoot $P4Jar
    $drill = Get-Content -LiteralPath "$RuntimeDir/p4-flyway-drill-latest.json" -Raw | ConvertFrom-Json
    Assert-P4Drill $drill $jarHash
} catch { $blockers.Add("Candidate verification failed: $($_.Exception.Message)") }

if (-not (Test-Path -LiteralPath $EnvFile)) { $blockers.Add("Backend env missing: $EnvFile") }
$dbEnv = Read-DotEnv $EnvFile
$qdrantEnvPath = Join-Path $RuntimeDir 'qdrant.env'
$qdrantEnv = Read-DotEnv $qdrantEnvPath
if (-not $qdrantEnv['QDRANT_API_KEY']) { $blockers.Add("QDRANT_API_KEY missing: $qdrantEnvPath") }

$mysqlExe = 'D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe'
if (-not (Test-Path -LiteralPath $mysqlExe)) {
    $mysqlExe = (Get-Command mysql.exe -ErrorAction SilentlyContinue).Source
}
$rowCount = $null
$chunkTextChars = $null
$vectorColumns = $null
$syncFailed = $null
$backlog = $null
if (-not $mysqlExe) {
    $blockers.Add('mysql.exe not found')
} elseif ($dbEnv['DB_PASSWORD'] -ne $null) {
    $dbUser = if ($dbEnv['DB_USERNAME']) { $dbEnv['DB_USERNAME'] } else { 'root' }
    $oldPassword = $env:MYSQL_PWD
    $env:MYSQL_PWD = $dbEnv['DB_PASSWORD']
    try {
        $rows = & $mysqlExe --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -N -B qq_chat -e @"
SELECT COUNT(*) FROM message_embedding;
SELECT COALESCE(SUM(CHAR_LENGTH(chunk_text)),0) FROM message_embedding;
SELECT COUNT(*) FROM information_schema.columns
 WHERE table_schema='qq_chat' AND table_name='message_embedding' AND column_name='vector';
SELECT COUNT(*) FROM kb_vector_sync WHERE status='FAILED';
SELECT COUNT(*) FROM kb_vector_sync WHERE status IN ('PENDING','DELETE_PENDING','PROCESSING','FAILED');
SELECT COUNT(*) FROM flyway_schema_history WHERE version='9' AND success=1;
SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' OR success=0;
"@
        if ($LASTEXITCODE -ne 0 -or $rows.Count -ne 7) { throw 'MySQL preflight query failed' }
        $rowCount = [int64]$rows[0]
        $chunkTextChars = [int64]$rows[1]
        $vectorColumns = [int]$rows[2]
        $syncFailed = [int64]$rows[3]
        $backlog = [int64]$rows[4]
        if ($backlog -ne 0) { $blockers.Add("Outbox backlog is $backlog") }
        if ($rows[5] -ne '1' -or $rows[6] -ne '0') { $blockers.Add('Expected successful V9, no V10 or failed Flyway records') }
        if ($vectorColumns -ne 1) { $blockers.Add('Production vector column is not present before cutover') }
        if ($syncFailed -ne 0) { $blockers.Add("Outbox has $syncFailed failed tasks") }
    } catch {
        $blockers.Add("MySQL preflight failed: $($_.Exception.Message)")
    } finally {
        if ($null -eq $oldPassword) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
        else { $env:MYSQL_PWD = $oldPassword }
    }
} else {
    $blockers.Add('DB_PASSWORD missing from backend env')
}

$qdrantHealthy = $false
$qdrantCount = $null
$aliasTarget = $null
try {
    $health = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
    $qdrantHealthy = $health.StatusCode -eq 200
    if ($qdrantEnv['QDRANT_API_KEY']) {
        $count = Invoke-RestMethod "http://127.0.0.1:6333/collections/$Collection/points/count" `
            -Method Post -ContentType 'application/json' -Body '{"exact":true}' `
            -Headers @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] } -TimeoutSec 30
        $qdrantCount = [int64]$count.result.count
        $aliases = Invoke-RestMethod 'http://127.0.0.1:6333/aliases' `
            -Headers @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] } -TimeoutSec 15
        $alias = $aliases.result.aliases | Where-Object { $_.alias_name -eq 'qqai_messages_current' } |
            Select-Object -First 1
        $aliasTarget = if ($alias) { $alias.collection_name } else { $null }
    }
} catch {
    $blockers.Add("Qdrant preflight failed: $($_.Exception.Message)")
}
if (-not $qdrantHealthy) { $blockers.Add('Qdrant health check failed') }
if (!$rowCount -or $rowCount -ne $qdrantCount) { $blockers.Add('MySQL and Qdrant totals differ or are empty') }
if ($aliasTarget -ne $Collection) { $blockers.Add("Alias qqai_messages_current points to $aliasTarget") }

$reconcileExit = $null
try {
    $python = Join-Path $RuntimeDir '.venv/Scripts/python.exe'
    $modelVersion = $dbEnv['KB_QDRANT_MODEL_VERSION']
    if (!$modelVersion) { throw 'Missing KB_QDRANT_MODEL_VERSION' }
    $model = if ($dbEnv['KB_EMBEDDING_MODEL']) { $dbEnv['KB_EMBEDDING_MODEL'] } else { 'BAAI/bge-small-zh-v1.5' }
    $dim = if ($dbEnv['KB_EMBEDDING_DIM']) { [int]$dbEnv['KB_EMBEDDING_DIM'] } else { 512 }
    & $python -B "$PSScriptRoot/import_mysql_vectors.py" --validate-only --validate-current `
        --runtime-dir $RuntimeDir --env-file $EnvFile --collection $Collection --model-version $modelVersion `
        --model $model --dim $dim *> $null
    $reconcileExit = $LASTEXITCODE
    if ($reconcileExit -ne 0) { throw "exit $reconcileExit" }
} catch { $blockers.Add("Group/account reconciliation failed: $($_.Exception.Message)") }

$backendListening = [bool](Get-NetTCPConnection -State Listen -LocalPort $BackendPort -ErrorAction SilentlyContinue)
$backendStatus = $null
if (-not $backendListening) {
    $blockers.Add("Backend port $BackendPort is not currently listening")
} else {
    try {
        $backendHealth = Invoke-RestMethod "http://127.0.0.1:$BackendPort/api/system/health" -TimeoutSec 5
        $backendStatus = $backendHealth.data.status
        if ($backendStatus -ne 'ok') { $blockers.Add("Backend status is $backendStatus") }
    } catch {
        $blockers.Add("Backend health failed: $($_.Exception.Message)")
    }
}

$embeddingStatus = $null
$embeddingModelPath = $null
try {
    $embeddingHealth = Invoke-RestMethod 'http://127.0.0.1:8099/health' -TimeoutSec 5
    $embeddingStatus = $embeddingHealth.status
    $embeddingModelPath = $embeddingHealth.modelPath
    if ($embeddingStatus -ne 'ok') {
        $blockers.Add("Embedding sidecar is not warmed: $embeddingStatus")
    }
    if (-not $embeddingModelPath -or -not (Test-Path -LiteralPath $embeddingModelPath)) {
        $blockers.Add("Embedding model path missing: $embeddingModelPath")
    }
} catch {
    $blockers.Add("Embedding sidecar health failed: $($_.Exception.Message)")
}

$diskFreeGB = $null
try {
    $drive = [System.IO.DriveInfo]::new((Split-Path -Qualifier $RuntimeDir))
    $diskFreeGB = [Math]::Round($drive.AvailableFreeSpace / 1GB, 2)
    if ($diskFreeGB -lt $MinimumFreeDiskGB) {
        $blockers.Add("Disk free space is $diskFreeGB GiB, below $MinimumFreeDiskGB GiB")
    }
} catch {
    $blockers.Add("Could not read disk free space: $($_.Exception.Message)")
}

$report = [ordered]@{
    checkedAt = (Get-Date).ToString('o')
    readyForCutover = $blockers.Count -eq 0
    blockers = @($blockers)
    warnings = @($warnings)
    readinessExit = $readinessExit
    readiness = $readiness
    p4Jar = $P4Jar
    jarSha256 = $jarHash
    drillCheckedAt = $drill.checkedAt
    reconcileExit = $reconcileExit
    migrationFile = $migrationFile
    mysqlRows = $rowCount
    chunkTextChars = $chunkTextChars
    productionVectorColumns = $vectorColumns
    outboxFailed = $syncFailed
    outboxBacklog = $backlog
    qdrantHealthy = $qdrantHealthy
    qdrantPoints = $qdrantCount
    aliasTarget = $aliasTarget
    backendListening = $backendListening
    backendStatus = $backendStatus
    embeddingStatus = $embeddingStatus
    embeddingModelPath = $embeddingModelPath
    diskFreeGB = $diskFreeGB
    minimumFreeDiskGB = $MinimumFreeDiskGB
    note = 'Read-only cutover preflight. It never stops services or changes MySQL/Qdrant data.'
}

$reportPath = Join-Path $RuntimeDir 'p4-cutover-preflight-latest.json'
Write-P4Json $report $reportPath
if ($CaptureBaseline -and $report.readyForCutover) {
    Write-P4Json $report (Join-Path $RuntimeDir 'p4-cutover-baseline.json')
}
$report | ConvertTo-Json -Depth 8
if (-not $report.readyForCutover) { exit 2 }
exit 0
