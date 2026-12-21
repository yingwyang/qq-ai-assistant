[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$EnvFile = '',
    [string]$P4Jar = '',
    [string]$Collection = 'qqai_messages_v1_512_cosine',
    [int]$RequiredDays = 14,
    [int]$BackendPort = 8081
)

$ErrorActionPreference = 'Stop'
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
& $readinessScript -RuntimeDir $RuntimeDir -RepoRoot $RepoRoot -EnvFile $EnvFile `
    -RequiredDays $RequiredDays | Out-Null
$readinessExit = $LASTEXITCODE
$readinessPath = Join-Path $RuntimeDir 'p4-readiness-latest.json'
$readiness = if (Test-Path -LiteralPath $readinessPath) {
    Get-Content -LiteralPath $readinessPath -Raw | ConvertFrom-Json
} else { $null }
if ($readinessExit -ne 0 -or -not $readiness -or -not $readiness.readyForP4) {
    $blockers.Add('P4 readiness gate is not ready')
}

$migrationFile = Join-Path $RepoRoot 'backend\src\main\resources\db\migration\V10__retire_message_embedding_vector.sql'
if (-not (Test-Path -LiteralPath $migrationFile)) {
    $blockers.Add("V10 migration missing: $migrationFile")
} else {
    $sql = Get-Content -LiteralPath $migrationFile -Raw -Encoding UTF8
    if ($sql -notmatch '(?im)^\s*ALTER\s+TABLE\s+message_embedding\s+DROP\s+COLUMN\s+vector\s*;') {
        $blockers.Add('V10 migration does not contain the expected DROP COLUMN statement')
    }
    if ($sql -match '(?im)DROP\s+TABLE|DELETE\s+FROM|TRUNCATE') {
        $blockers.Add('V10 migration contains a destructive statement beyond DROP COLUMN')
    }
}

if (-not (Test-Path -LiteralPath $P4Jar)) {
    $blockers.Add("P4 jar missing: $P4Jar")
} elseif ((Get-Item -LiteralPath $P4Jar).Length -lt 50MB) {
    $blockers.Add("P4 jar is unexpectedly small: $P4Jar")
}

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
"@
        if ($LASTEXITCODE -ne 0 -or $rows.Count -lt 4) { throw 'MySQL preflight query failed' }
        $rowCount = [int64]$rows[0]
        $chunkTextChars = [int64]$rows[1]
        $vectorColumns = [int]$rows[2]
        $syncFailed = [int64]$rows[3]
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
try {
    $health = Invoke-WebRequest 'http://127.0.0.1:6333/healthz' -UseBasicParsing -TimeoutSec 5
    $qdrantHealthy = $health.StatusCode -eq 200
    if ($qdrantEnv['QDRANT_API_KEY']) {
        $info = Invoke-RestMethod "http://127.0.0.1:6333/collections/$Collection" `
            -Headers @{ 'api-key' = $qdrantEnv['QDRANT_API_KEY'] } -TimeoutSec 15
        $qdrantCount = [int64]$info.result.points_count
    }
} catch {
    $blockers.Add("Qdrant preflight failed: $($_.Exception.Message)")
}
if (-not $qdrantHealthy) { $blockers.Add('Qdrant health check failed') }

$backendListening = [bool](Get-NetTCPConnection -State Listen -LocalPort $BackendPort -ErrorAction SilentlyContinue)
if (-not $backendListening) { $warnings.Add("Backend port $BackendPort is not currently listening") }

$report = [ordered]@{
    checkedAt = (Get-Date).ToString('o')
    readyForCutover = $blockers.Count -eq 0
    blockers = @($blockers)
    warnings = @($warnings)
    readinessExit = $readinessExit
    readiness = $readiness
    p4Jar = $P4Jar
    migrationFile = $migrationFile
    mysqlRows = $rowCount
    chunkTextChars = $chunkTextChars
    productionVectorColumns = $vectorColumns
    outboxFailed = $syncFailed
    qdrantHealthy = $qdrantHealthy
    qdrantPoints = $qdrantCount
    backendListening = $backendListening
    note = 'Read-only cutover preflight. It never stops services or changes MySQL/Qdrant data.'
}

$reportPath = Join-Path $RuntimeDir 'p4-cutover-preflight-latest.json'
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $reportPath -Encoding UTF8
$baselinePath = Join-Path $RuntimeDir 'p4-cutover-baseline.json'
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $baselinePath -Encoding UTF8
$report | ConvertTo-Json -Depth 8
if (-not $report.readyForCutover) { exit 2 }
