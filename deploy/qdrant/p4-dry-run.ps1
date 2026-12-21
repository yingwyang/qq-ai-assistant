#Requires -Version 7.2
[CmdletBinding()]
param(
    [string]$RuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path,
    [string]$CandidateRoot = '',
    [string]$BackupFile = '',
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [string]$MysqlBin = 'D:\Program Files\MySQL\MySQL Server 9.5\bin'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'P4Artifact.ps1')
if (!$CandidateRoot) {
    $CandidateRoot = if (Test-Path "$RepoRoot/backend/src/main/resources/db/migration/V10__*.sql") {
        $RepoRoot
    } else { (Resolve-Path "$RepoRoot/../qq-ai-assistant-p4").Path }
}
$jar = Join-Path $CandidateRoot 'backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar'
if (!$BackupFile) {
    $BackupFile = Get-ChildItem -LiteralPath "$RepoRoot/backups" -Filter 'qq_chat-*.sql.qqbak' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (!$BackupFile -or !$BackupFile.EndsWith('.sql.qqbak')) { throw 'Supply an encrypted .sql.qqbak backup' }
Import-Module (Join-Path $RepoRoot 'backend/scripts/lib/BackupCrypto.psm1') -Force
$client = (Get-Item -LiteralPath (Join-Path $MysqlBin 'mysql.exe')).FullName
$server = (Get-Item -LiteralPath (Join-Path $MysqlBin 'mysqld.exe')).FullName
$parent = (Get-Item -LiteralPath $RuntimeDir).FullName
$leaf = 'p4-drill-' + [guid]::NewGuid().ToString('N')
$work = Join-Path $parent $leaf
$data = Join-Path $work 'data'
$dump = Join-Path $work 'restore.sql'
$init = Join-Path $work 'init.sql'
$daemon = $null
$verified = $false
$previousPassword = $env:MYSQL_PWD
$clock = [Diagnostics.Stopwatch]::StartNew()
$result = [ordered]@{
    checkedAt = [datetimeoffset]::Now.ToString('o')
    backupFile = (Split-Path $BackupFile -Leaf)
    success = $false
    stage = 'artifact'
    cleanup = $false
}

function Invoke-DrillQuery([string]$Sql, [string]$Schema = 'qqai_p4_drill') {
    if (!$verified -or $daemon.HasExited) { throw 'Drill server not verified' }
    $rows = & $client @connection -N -B $Schema -e $Sql
    if ($LASTEXITCODE) { throw "Query failed in $Schema" }
    return $rows
}

function Restore-DrillCopy([string]$Schema) {
    Invoke-DrillQuery "CREATE DATABASE $Schema CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci" 'mysql'
    $psi = [Diagnostics.ProcessStartInfo]::new($client)
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardError = $true
    foreach ($arg in $connection + @('--binary-mode','--default-character-set=utf8mb4',$Schema)) {
        $psi.ArgumentList.Add($arg)
    }
    $restore = [Diagnostics.Process]::Start($psi)
    try {
        $err = $restore.StandardError.ReadToEndAsync()
        $file = [IO.File]::OpenRead($dump)
        try { $file.CopyTo($restore.StandardInput.BaseStream) } finally { $file.Dispose() }
        $restore.StandardInput.Close()
        $restore.WaitForExit()
        if ($restore.ExitCode) { throw "Restore into $Schema failed (exit $($restore.ExitCode))" }
    } finally {
        if (!$restore.HasExited) { $restore.Kill(); $restore.WaitForExit() }
        $restore.Dispose()
    }
}

function Get-DrillStats([string]$Schema) {
    $rows = @(Invoke-DrillQuery @"
SELECT COUNT(*), SUM(CHAR_LENGTH(chunk_text)),
 HEX(BIT_XOR(UNHEX(SHA2(JSON_ARRAY(id,chunk_index,chunk_text,content_hash,created_at,dim,group_id,message_id,model),256))))
 FROM message_embedding;
SELECT COUNT(*) FROM information_schema.columns
 WHERE table_schema=DATABASE() AND table_name='message_embedding' AND column_name='vector';
SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=1;
SELECT COUNT(*) FROM flyway_schema_history WHERE version='9' AND success=1;
SELECT file_size FROM information_schema.innodb_tablespaces WHERE name=CONCAT(DATABASE(),'/message_embedding');
CHECKSUM TABLE message_embedding;
"@ $Schema)
    if ($rows.Count -ne 6 -or $rows[3] -ne '1') { throw 'Missing V9 history or table statistics' }
    $metadata = $rows[0] -split "`t"
    $checksum = ($rows[5] -split "`t")[1]
    if ($metadata[2] -notmatch '^[a-fA-F0-9]{64}$' -or $checksum -notmatch '^\d+$' -or [long]$metadata[0] -le 0) {
        throw 'Missing data or invalid checksum'
    }
    return [ordered]@{
        rows = [long]$metadata[0]; textChars = [long]$metadata[1]; metadataDigest = $metadata[2]
        vectorColumns = [int]$rows[1]; flywayV10 = [int]$rows[2]
        tablespaceBytes = [long]$rows[4]; tableChecksum = $checksum
    }
}

New-Item -ItemType Directory -Path $work | Out-Null
try {
    & (Get-Module BackupCrypto) { param($dir) Set-RestrictedBackupKeyAcl -Path $dir -Directory } $work
    $result.jarSha256 = Test-P4Artifact -RepoRoot $CandidateRoot -Jar $jar -ExtractDir $work
    $result.stage = 'decrypt'
    $result.backupSha256 = (Get-FileHash -LiteralPath $BackupFile).Hash
    if ($result.backupSha256 -ne ((Get-Content -LiteralPath "$BackupFile.sha256" -Raw) -split '\s+')[0]) {
        throw 'Encrypted backup checksum mismatch'
    }
    $plain = Unprotect-QqaiBackupFile -InputFile $BackupFile -OutputFile $dump -KeyFile $BackupKeyFile
    $plainHash = $BackupFile.Substring(0, $BackupFile.Length - 6) + '.sha256'
    if ($plain.sha256 -ne ((Get-Content -LiteralPath $plainHash -Raw) -split '\s+')[0]) {
        throw 'Restored SQL checksum mismatch'
    }
    $result.backupVerified = $true
    $result.stage = 'initialize'
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { $port = $listener.LocalEndpoint.Port } finally { $listener.Stop() }
    if ($port -lt 1024 -or $port -eq 3306) { throw 'Unsafe temporary port' }
    $result.port = $port
    $connection = @('--no-defaults','--no-login-paths','--protocol=TCP','--host=127.0.0.1',
        "--port=$port",'--user=root','--connect-timeout=3')
    $env:MYSQL_PWD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    "ALTER USER 'root'@'localhost' IDENTIFIED BY '$env:MYSQL_PWD';" | Set-Content -LiteralPath $init -Encoding ascii
    $opts = @('--no-defaults',"--basedir=$(Split-Path $MysqlBin -Parent)","--datadir=$data",
        '--mysqlx=OFF','--event-scheduler=OFF','--skip-log-bin','--secure-file-priv=NULL','--local-infile=OFF',
        '--innodb-flush-log-at-trx-commit=2',"--log-error=$work/mysqld.log")
    & $server @opts --initialize-insecure
    if ($LASTEXITCODE) { throw 'Temporary MySQL initialization failed' }
    $psi = [Diagnostics.ProcessStartInfo]::new($server)
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    foreach ($arg in $opts + @('--bind-address=127.0.0.1',"--port=$port","--init-file=$init")) {
        $psi.ArgumentList.Add($arg)
    }
    $daemon = [Diagnostics.Process]::Start($psi)
    $deadline = [datetime]::Now.AddSeconds(60)
    do {
        Start-Sleep -Milliseconds 500
        if ($daemon.HasExited) { throw 'Isolated mysqld exited during startup' }
        $actual = & $client @connection -N -B --raw -e 'SELECT @@datadir' 2>$null
        if (!$LASTEXITCODE -and $actual) {
            if ([IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($actual)) -ne $data) {
                throw 'Temporary data directory mismatch'
            }
            $verified = $true
        }
    } until ($verified -or [datetime]::Now -gt $deadline)
    if (!$verified) { throw 'Temporary server did not start' }
    Remove-Item -LiteralPath $init
    $result.stage = 'restore'
    Write-Host "Restoring verified backup into standalone MySQL on loopback port $port"
    Restore-DrillCopy 'qqai_p4_drill'
    $result.before = $before = Get-DrillStats 'qqai_p4_drill'
    if ($before.vectorColumns -ne 1 -or $before.flywayV10 -ne 0) { throw 'Not a pre-P4 backup' }
    $result.stage = 'flyway'
    & java -cp "$work/*" "$PSScriptRoot/P4FlywayDrill.java" $port $data "$work/sql"
    if ($LASTEXITCODE) { throw 'Candidate Flyway replay failed' }
    $result.flywayValidated = $true
    $optimize = @(Invoke-DrillQuery 'OPTIMIZE TABLE message_embedding')
    if ($optimize[-1] -notmatch 'status\s+OK$') { throw 'Table rebuild failed' }
    $result.after = $after = Get-DrillStats 'qqai_p4_drill'
    $result.reclaimedMiB = [Math]::Round(($before.tablespaceBytes - $after.tablespaceBytes) / 1MB, 2)
    if ($after.vectorColumns -ne 0 -or $after.flywayV10 -ne 1 -or $result.reclaimedMiB -le 0 -or
        $before.rows -ne $after.rows -or $before.textChars -ne $after.textChars -or
        $before.metadataDigest -ne $after.metadataDigest) { throw 'Post-migration check failed' }
    $result.stage = 'rollback'
    Write-Host 'Restoring a second copy to verify rollback including vector contents'
    Restore-DrillCopy 'qqai_p4_rollback'
    $result.rollback = $rollback = Get-DrillStats 'qqai_p4_rollback'
    foreach ($key in 'rows','textChars','metadataDigest','vectorColumns','flywayV10','tableChecksum') {
        if ($before[$key] -ne $rollback[$key]) { throw "Rollback mismatch: $key" }
    }
    $result.stage = 'complete'
} finally {
    try {
        if ($daemon -and !$daemon.HasExited) {
            if ($verified) { & $client @connection -e 'SHUTDOWN' 2>$null | Out-Null }
            if (!$daemon.WaitForExit(15000)) { $daemon.Kill(); $daemon.WaitForExit() }
        }
        $resolved = (Get-Item -LiteralPath $work).FullName
        if ((Split-Path $resolved -Parent) -ne $parent -or (Split-Path $resolved -Leaf) -ne $leaf -or
            $leaf -notmatch '^p4-drill-[0-9a-f]{32}$') { throw 'Unexpected drill workspace' }
        Remove-Item -LiteralPath $resolved -Recurse -Force
        $result.cleanup = $true
    } finally {
        $env:MYSQL_PWD = $previousPassword
        $result.elapsedSeconds = [Math]::Round($clock.Elapsed.TotalSeconds, 1)
        $result.success = $result.cleanup -and $result.stage -eq 'complete'
        $json = $result | ConvertTo-Json -Depth 5
        $json | Set-Content -LiteralPath "$parent/p4-flyway-drill-latest.json" -Encoding utf8
        $json
    }
}
