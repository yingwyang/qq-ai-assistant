#Requires -Version 7.2
# Offline performance verification only. The server must have a newly created, private data directory.
[CmdletBinding()]
param(
    [ValidateSet('groups','index','snapshot','neighbors','all')][string]$Mode='all',
    [string]$RuntimeDir=(Resolve-Path "$PSScriptRoot/../../qdrant-runtime").Path,
    [string]$BackupFile='',
    [string]$BackupKeyFile=(Join-Path $PSScriptRoot '../../backup-secrets/qqai-backup.key'),
    [string]$MysqlBin='D:\Program Files\MySQL\MySQL Server 9.5\bin'
)
$ErrorActionPreference='Stop'
$RepoRoot=(Resolve-Path "$PSScriptRoot/..").Path
$out=(New-Item -ItemType Directory -Path "$PSScriptRoot/runs/$(Get-Date -Format 'yyyyMMdd-HHmmss')-verify-$Mode").FullName
Write-Host $out
if (!$BackupFile) {
    $BackupFile = Get-ChildItem -LiteralPath "$RepoRoot/backups" -Filter 'qq_chat-*.sql.qqbak' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (!$BackupFile -or !$BackupFile.EndsWith('.sql.qqbak')) { throw 'Supply an encrypted .sql.qqbak backup' }
Import-Module (Join-Path $RepoRoot 'backend/scripts/lib/BackupCrypto.psm1') -Force
$client = (Get-Item -LiteralPath (Join-Path $MysqlBin 'mysql.exe')).FullName
$server = (Get-Item -LiteralPath (Join-Path $MysqlBin 'mysqld.exe')).FullName
$parent = (Get-Item -LiteralPath $RuntimeDir).FullName
$leaf = 'perf-mysql-' + [guid]::NewGuid().ToString('N')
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
    stage = 'tests'
    mode = $Mode
    base = (git -C $RepoRoot rev-parse HEAD)
    javaVersion = (Get-Command java.exe).Version.ToString()
    mysqlVersion = (Get-Command $server).Version.ToString()
    pwshVersion = $PSVersionTable.PSVersion.ToString()
    sources = @(Get-FileHash "$RepoRoot/backend/src/main/java/com/qqai/service/RecentGroupStatsService.java",
        "$RepoRoot/backend/src/main/java/com/qqai/kb/KbNeighborhoodExpander.java","$PSScriptRoot/*.java",
        "$PSScriptRoot/verify.ps1","$PSScriptRoot/baseline-last-recv.sql" | ForEach-Object {
        @{name=(Split-Path $_.Path -Leaf); sha256=$_.Hash}
    })
    cleanup = $false
}

function Invoke-DrillQuery([string]$Sql, [string]$Schema = 'qqai_perf') {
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

New-Item -ItemType Directory -Path $work | Out-Null
try {
    & (Get-Module BackupCrypto) { param($dir) Set-RestrictedBackupKeyAcl -Path $dir -Directory } $work
    Copy-Item -LiteralPath "$RepoRoot/backend/pom.xml","$RepoRoot/backend/src" -Destination $work -Recurse
    Push-Location $work
    try {
        $tests='RecentGroupStatsServiceTest,MessageServiceRecentGroupsMergeTest,MessageServiceRecentGroupsTest,MessageServiceRecentGroupsPinTest,KbNeighborhoodExpanderTest,KbControllerNeighborhoodTest'
        & mvn.cmd -B -ntp "-Dtest=$tests" test dependency:build-classpath '-Dmdep.outputFile=cp.txt' *> build.log
        Get-Content build.log | Select-String 'Tests run: .*Failures:|BUILD (SUCCESS|FAILURE)' |
            ForEach-Object {$_.Line} | Set-Content -LiteralPath "$out/tests.txt"
        if ($LASTEXITCODE) { Get-Content build.log -Tail 12; throw 'Regression tests failed' }
        $cp = "$work/target/classes;$work/target/test-classes;" + (Get-Content cp.txt -Raw).Trim()
        $files = @("$PSScriptRoot/PerfDb.java")
        if ($Mode -ne 'neighbors') { $files += "$PSScriptRoot/GroupPerf.java" }
        if ($Mode -in 'neighbors','all') { $files += "$PSScriptRoot/NeighborPerf.java" }
        & javac -proc:none -encoding UTF-8 -cp $cp -d "$work/target/test-classes" @files
        if ($LASTEXITCODE) { throw 'Harness compilation failed' }
    } finally { Pop-Location }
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
        '--innodb-flush-log-at-trx-commit=1','--innodb-buffer-pool-size=134217728',"--log-error=$work/mysqld.log")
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
    # On Windows the mysqld launcher may spawn a separate process to serve connections.
    $listenerPid = (Get-NetTCPConnection -State Listen -LocalAddress 127.0.0.1 -LocalPort $port).OwningProcess
    $worker = Get-Process -Id $listenerPid
    if ($worker.Path -ne $server) { throw 'Unexpected MySQL listener' }
    $result.mysqlWorker = $listenerPid
    Remove-Item -LiteralPath $init
    $result.stage = 'restore'
    Write-Host "Restoring verified backup into standalone MySQL on loopback port $port"
    Restore-DrillCopy 'qqai_perf'
    Remove-Item -LiteralPath $dump
    $targets = switch ($Mode) {
        'all' { 'groups','index','neighbors' }
        'snapshot' { 'groups','index' }
        default { $Mode }
    }
    foreach ($target in $targets) {
        $result.stage = $target
        $class = if ($target -eq 'neighbors') { 'NeighborPerf' } else { 'GroupPerf' }
        $signal = [Threading.ManualResetEventSlim]::new()
        $monitor = Start-ThreadJob -ArgumentList $listenerPid,$signal -ScriptBlock {
            param($serverId,$signal)
            $service = Get-Process -Id $serverId
            do {
                $service.Refresh()
                [pscustomobject]@{ts=[datetimeoffset]::UtcNow.ToUnixTimeMilliseconds()
                    rss=$service.WorkingSet64; cpuMs=$service.TotalProcessorTime.TotalMilliseconds}
            } until ($signal.Wait(50))
        }
        try {
            & java -Xms128m -Xmx512m -cp $cp "com.qqai.service.$class" $port $data $target $PSScriptRoot `
                2> "$work/java.log" | ForEach-Object {
                if ($_ -match '^SAMPLE (.+)$') {
                    $matches[1] | Add-Content -LiteralPath "$out/$target.jsonl" -Encoding utf8
                } elseif ($_ -like 'CHECK *') {Write-Host $_}
            }
            if ($LASTEXITCODE) {
                Get-Content "$work/java.log" | Where-Object {$_ -match 'Exception in thread|Caused by:|AssertionError'} |
                    Select-Object -Last 3
                throw "Verification failed in $target"
            }
            if (!(Test-Path -LiteralPath "$out/$target.jsonl")) {throw 'Missing performance results'}
        } finally {
            $signal.Set()
            $monitor | Receive-Job -Wait -AutoRemoveJob | Export-Csv -Path "$out/$target-mysql.csv"
            $signal.Dispose()
        }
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
            $leaf -notmatch '^perf-mysql-[0-9a-f]{32}$') { throw 'Unexpected drill workspace' }
        Remove-Item -LiteralPath $resolved -Recurse -Force
        $result.cleanup = $true
    } finally {
        $env:MYSQL_PWD = $previousPassword
        $result.elapsedSeconds = [Math]::Round($clock.Elapsed.TotalSeconds, 1)
        $result.success = $result.cleanup -and $result.stage -eq 'complete'
        $json = $result | ConvertTo-Json -Depth 5
        $json | Set-Content -LiteralPath "$out/environment.json" -Encoding utf8
        Write-Host "success=$($result.success), elapsed=$($result.elapsedSeconds)s, cleanup=$($result.cleanup)"
    }
}
