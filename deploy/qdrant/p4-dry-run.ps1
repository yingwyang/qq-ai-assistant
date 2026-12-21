[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = '',
    [string]$BackupFile = '',
    [string]$EnvFile = ''
)

$ErrorActionPreference = 'Stop'
if (-not $RepoRoot) { $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
if (-not $EnvFile) { $EnvFile = Join-Path $RepoRoot 'backend\.env' }
if (-not (Test-Path -LiteralPath $EnvFile)) { throw "Backend env file not found: $EnvFile" }
if (-not $BackupFile) {
    $BackupFile = Get-ChildItem 'D:\ai\Documents\qq-web\backups\vector-phase0' -Filter '*.sql' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $BackupFile -or -not (Test-Path -LiteralPath $BackupFile)) { throw 'MySQL backup not found' }
$migrationFile = Join-Path $RepoRoot 'backend\src\main\resources\db\migration\V10__retire_message_embedding_vector.sql'
if (-not (Test-Path -LiteralPath $migrationFile)) { throw "V10 migration not found: $migrationFile" }

function Read-DotEnv([string]$path) {
    $map = @{}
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

$mysql = 'D:\Program Files\MySQL\MySQL Server 9.5\bin\mysql.exe'
if (-not (Test-Path -LiteralPath $mysql)) { $mysql = (Get-Command mysql.exe -ErrorAction Stop).Source }
$envMap = Read-DotEnv $EnvFile
$dbUser = if ($envMap['DB_USERNAME']) { $envMap['DB_USERNAME'] } else { 'root' }
$tempDb = 'qq_chat_p4_dry_run_' + (Get-Date -Format 'yyyyMMdd_HHmmss')
if ($tempDb -notmatch '^qq_chat_p4_dry_run_[0-9_]+$') { throw 'Unsafe temporary database name' }

$oldPassword = $env:MYSQL_PWD
$env:MYSQL_PWD = $envMap['DB_PASSWORD']
try {
    & $mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -e `
        "CREATE DATABASE $tempDb CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    if ($LASTEXITCODE -ne 0) { throw 'Failed to create temporary database' }

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $mysql
    $psi.Arguments = "--protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser --default-character-set=utf8mb4 $tempDb"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $input = [System.IO.File]::OpenRead($BackupFile)
    try { $input.CopyTo($process.StandardInput.BaseStream) } finally { $input.Dispose() }
    $process.StandardInput.Close()
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw "Restore failed: $($stderrTask.Result)" }

    $before = & $mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -N -B $tempDb -e @"
SELECT ROUND(data_length/1024/1024,2), ROUND(index_length/1024/1024,2), table_rows
FROM information_schema.tables WHERE table_schema='$tempDb' AND table_name='message_embedding';
SELECT COUNT(*), COALESCE(SUM(CHAR_LENGTH(chunk_text)),0) FROM message_embedding;
SELECT file_size FROM information_schema.innodb_tablespaces WHERE name='$tempDb/message_embedding';
"@
    $beforeCols = $before[0] -split "`t"
    $beforeCount = ($before[1] -split "`t")[0]
    $beforeTextBytes = ($before[1] -split "`t")[1]
    $fileSizeBefore = [int64]$before[2]

    $migrationSql = Get-Content -LiteralPath $migrationFile -Raw -Encoding UTF8
    & $mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser $tempDb -e `
        "$migrationSql`nOPTIMIZE TABLE message_embedding;"
    if ($LASTEXITCODE -ne 0) { throw 'V10 migration or OPTIMIZE failed' }

    $after = & $mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -N -B $tempDb -e @"
SELECT ROUND(data_length/1024/1024,2), ROUND(index_length/1024/1024,2), table_rows
FROM information_schema.tables WHERE table_schema='$tempDb' AND table_name='message_embedding';
SELECT COUNT(*), COALESCE(SUM(CHAR_LENGTH(chunk_text)),0) FROM message_embedding;
SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='$tempDb' AND table_name='message_embedding' AND column_name='vector';
SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='$tempDb' AND table_name='message_embedding' AND column_name IN ('chunk_text','content_hash','model','dim','message_id','group_id');
SELECT file_size FROM information_schema.innodb_tablespaces WHERE name='$tempDb/message_embedding';
"@
    $afterCols = $after[0] -split "`t"
    $afterCount = ($after[1] -split "`t")[0]
    $afterTextBytes = ($after[1] -split "`t")[1]
    $vectorColumns = [int]$after[2]
    $criticalColumns = [int]$after[3]
    $fileSizeAfter = [int64]$after[4]

    $beforeMiB = [double]$beforeCols[0] + [double]$beforeCols[1]
    $afterMiB = [double]$afterCols[0] + [double]$afterCols[1]
    $report = [ordered]@{
        checkedAt = (Get-Date).ToString('o')
        backupFile = $BackupFile
        envFile = $EnvFile
        migrationFile = $migrationFile
        temporaryDatabase = $tempDb
        rowCountBefore = [int64]$beforeCount
        rowCountAfter = [int64]$afterCount
        chunkTextCharsBefore = [int64]$beforeTextBytes
        chunkTextCharsAfter = [int64]$afterTextBytes
        dataAndIndexMiBBefore = [Math]::Round($beforeMiB, 2)
        dataAndIndexMiBAfter = [Math]::Round($afterMiB, 2)
        reclaimedMiB = [Math]::Round($beforeMiB - $afterMiB, 2)
        tablespaceMiBBefore = [Math]::Round($fileSizeBefore / 1MB, 2)
        tablespaceMiBAfter = [Math]::Round($fileSizeAfter / 1MB, 2)
        tablespaceReclaimedMiB = [Math]::Round(($fileSizeBefore - $fileSizeAfter) / 1MB, 2)
        vectorColumnRemaining = $vectorColumns
        criticalColumnsRemaining = $criticalColumns
        success = ($beforeCount -eq $afterCount -and $beforeTextBytes -eq $afterTextBytes -and
            $vectorColumns -eq 0 -and $criticalColumns -eq 6 -and $fileSizeAfter -lt $fileSizeBefore)
    }
    $reportPath = Join-Path $RuntimeDir 'p4-dry-run-latest.json'
    $report | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $reportPath -Encoding UTF8
    $report | ConvertTo-Json -Depth 4
    if (-not $report.success) { exit 2 }
} finally {
    & $mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u $dbUser -e "DROP DATABASE IF EXISTS $tempDb;" | Out-Null
    if ($null -eq $oldPassword) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $oldPassword }
}
