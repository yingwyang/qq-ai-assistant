#!/usr/bin/env pwsh
# Monthly all-asset disaster recovery drill.
#
# MySQL is recreated and compared with a temporary database. Qdrant is restored
# from the encrypted snapshot into a temporary collection through the HTTP API.
# Redis is loaded by an isolated temporary server. Media/config is decrypted and
# fully listed with tar. Decrypted data and keys are never written to the report.

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$QdrantRuntimeDir = 'D:\ai\Documents\qq-web\qdrant-runtime',
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [string]$RedisHost = '127.0.0.1',
    [int]$RedisPort = 6379,
    [string]$RedisServer = 'D:\Redis\redis-server.exe',
    [string]$RedisCli = 'D:\Redis\redis-cli.exe',
    [string]$QdrantUrl,
    [string]$QdrantApiKey,
    [string]$WorkRoot,
    [int]$LogRetentionDays = 90,
    [int]$WorkRetentionDays = 7,
    [switch]$SkipMysql,
    [switch]$SkipQdrant,
    [switch]$SkipRedis,
    [switch]$SkipMediaArchive,
    [string]$WebhookUrl
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force

function Read-DotEnv {
    param([Parameter(Mandatory)][string]$Path)
    $result = @{}
    if (-not (Test-Path -LiteralPath $Path)) { return $result }
    Get-Content -LiteralPath $Path | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $result[$matches[1]] = $matches[2].Trim().Trim('"').Trim("'")
        }
    }
    return $result
}

function Write-DrillLog {
    param([Parameter(Mandatory)][string]$Message)
    $line = "[{0}] {1}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Message.TrimEnd()
    Add-Content -LiteralPath $script:LogFile -Encoding UTF8 -Value $line
    Write-Host $line
}

function Get-FreeTcpPort {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    try {
        $listener.Start()
        return ([Net.IPEndPoint]$listener.LocalEndpoint).Port
    } finally {
        $listener.Stop()
    }
}

function Remove-WorkTree {
    param([Parameter(Mandatory)][string]$Path)
    $root = [IO.Path]::GetFullPath($script:WorkRoot).TrimEnd('\') + '\'
    $target = [IO.Path]::GetFullPath($Path)
    if (-not $target.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to remove path outside drill work root: $target"
    }
    if (Test-Path -LiteralPath $target) {
        Remove-Item -LiteralPath $target -Recurse -Force
    }
}

function Invoke-MysqlDrill {
    $scriptPath = Join-Path $PSScriptRoot 'db-backup.ps1'
    $output = & pwsh -NoProfile -File $scriptPath -RepoRoot $RepoRoot -Verify `
        -BackupKeyFile $BackupKeyFile 2>&1 | Out-String
    $code = $LASTEXITCODE
    Write-DrillLog "MySQL drill output (exit=$code):`n$output"
    if ($code -ne 0) { throw "MySQL backup/restore drill failed with exit=$code" }
    if ($output -notmatch '\[verify\] OK') { throw 'MySQL drill did not report a successful table-count comparison' }
    if ($output -notmatch 'Encrypted backup decrypt round-trip: ok') {
        throw 'MySQL drill did not report a successful encrypted-backup round trip'
    }
    return [ordered]@{
        verified = $true
        encryptedRoundTrip = $true
    }
}

function Invoke-RedisDrill {
    if (-not (Test-Path -LiteralPath $RedisServer)) { throw "Redis server not found: $RedisServer" }
    if (-not (Test-Path -LiteralPath $RedisCli)) { throw "redis-cli not found: $RedisCli" }
    $backup = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'backups\redis') -Filter 'dump-*.rdb.qqbak' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $backup) { throw 'No encrypted Redis RDB backup found' }

    $redisWork = Join-Path $script:DrillWorkDir 'redis'
    New-Item -ItemType Directory -Path $redisWork -Force | Out-Null
    $plainRdb = Join-Path $redisWork 'restored.rdb'
    $configPath = Join-Path $redisWork 'redis.conf'
    $redisLog = Join-Path $redisWork 'redis.log'
    $stdoutPath = Join-Path $redisWork 'redis.stdout.log'
    $stderrPath = Join-Path $redisWork 'redis.stderr.log'
    $process = $null
    $port = $null

    try {
        $decrypted = Unprotect-QqaiBackupFile -InputFile $backup.FullName -OutputFile $plainRdb `
            -KeyFile $BackupKeyFile -Force
        $magicStream = [IO.File]::OpenRead($plainRdb)
        try {
            $magicBytes = New-Object byte[] 5
            $read = $magicStream.Read($magicBytes, 0, 5)
        } finally {
            $magicStream.Dispose()
        }
        $magic = if ($read -eq 5) { [Text.Encoding]::ASCII.GetString($magicBytes) } else { '' }
        if ($magic -ne 'REDIS') { throw "Decrypted Redis RDB has invalid magic: $magic" }

        $port = Get-FreeTcpPort
        @"
bind 127.0.0.1
protected-mode yes
port $port
dir .
dbfilename restored.rdb
save ""
appendonly no
daemonize no
logfile redis.log
"@ | Set-Content -LiteralPath $configPath -Encoding ascii

        # This Windows Redis is an MSYS build. Run it with a relative config name
        # so MSYS does not rewrite the drive-letter path into a POSIX path.
        $process = Start-Process -FilePath $RedisServer -ArgumentList 'redis.conf' -WorkingDirectory $redisWork `
            -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath
        $deadline = (Get-Date).AddSeconds(60)
        $pong = $null
        do {
            Start-Sleep -Milliseconds 500
            $process.Refresh()
            if ($process.HasExited) {
                $tailParts = @()
                foreach ($candidate in @($redisLog, $stderrPath, $stdoutPath)) {
                    if (Test-Path -LiteralPath $candidate) {
                        $tailParts += "[$(Split-Path -Leaf $candidate)]"
                        $tailParts += (Get-Content -LiteralPath $candidate -Tail 30)
                    }
                }
                $tail = $tailParts -join "`n"
                throw "Temporary Redis exited during RDB load (exit=$($process.ExitCode)): $tail"
            }
            $pong = & $RedisCli -h 127.0.0.1 -p $port --raw ping 2>$null
        } while ($pong -ne 'PONG' -and (Get-Date) -lt $deadline)
        if ($pong -ne 'PONG') { throw 'Temporary Redis did not answer PING within 60 seconds' }

        $dbsizeText = & $RedisCli -h 127.0.0.1 -p $port --raw dbsize
        if ($LASTEXITCODE -ne 0) { throw 'Temporary Redis DBSIZE failed' }
        $restoredDbsize = [int64]$dbsizeText

        $cfg = Read-DotEnv (Join-Path $RepoRoot 'backend\.env')
        $oldAuth = $env:REDISCLI_AUTH
        if ($cfg['REDIS_PASSWORD']) { $env:REDISCLI_AUTH = $cfg['REDIS_PASSWORD'] }
        try {
            $sourceDbsizeText = & $RedisCli -h $RedisHost -p $RedisPort --raw dbsize 2>$null
            $sourceDbsize = if ($LASTEXITCODE -eq 0) { [int64]$sourceDbsizeText } else { $null }
        } finally {
            $env:REDISCLI_AUTH = $oldAuth
        }

        return [ordered]@{
            backup = $backup.FullName
            backupBytes = $backup.Length
            decryptedSha256 = $decrypted.sha256
            restoredDbsize = $restoredDbsize
            currentSourceDbsize = $sourceDbsize
            countMatchesCurrentSource = ($null -ne $sourceDbsize -and $restoredDbsize -eq $sourceDbsize)
            temporaryPort = $port
        }
    } finally {
        if ($process) {
            try { & $RedisCli -h 127.0.0.1 -p $port --raw shutdown nosave 2>$null | Out-Null } catch {}
            Start-Sleep -Milliseconds 500
            $process.Refresh()
            if (-not $process.HasExited) { Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue }
        }
        Remove-WorkTree $redisWork
    }
}

function Invoke-QdrantDrill {
    if (-not $QdrantUrl) { throw 'Qdrant URL is not configured' }
    $base = $QdrantUrl.TrimEnd('/')
    $headers = @{}
    if ($QdrantApiKey) { $headers['api-key'] = $QdrantApiKey }

    $snapshotDir = Join-Path $QdrantRuntimeDir 'snapshots-export'
    $manifestFile = Get-ChildItem -LiteralPath $snapshotDir -Filter 'snapshot-*.manifest.json' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $manifestFile) { throw 'No Qdrant snapshot manifest found' }
    $manifest = Get-Content -LiteralPath $manifestFile.FullName -Raw | ConvertFrom-Json
    if (-not $manifest.encryptedSnapshot) { throw 'Latest Qdrant snapshot has no encrypted copy' }
    $encryptedPath = Join-Path $snapshotDir $manifest.encryptedSnapshot
    if (-not (Test-Path -LiteralPath $encryptedPath)) { throw "Encrypted Qdrant snapshot not found: $encryptedPath" }

    $qdrantWork = Join-Path $script:DrillWorkDir 'qdrant'
    New-Item -ItemType Directory -Path $qdrantWork -Force | Out-Null
    $plainSnapshot = Join-Path $qdrantWork 'restored.snapshot'
    $tempCollection = 'qqai_restore_drill_' + (Get-Date -Format 'yyyyMMdd_HHmmss') + '_' +
        [guid]::NewGuid().ToString('N').Substring(0, 6)
    $collectionCreated = $false
    $bodyFailure = $null
    try {
        $decrypted = Unprotect-QqaiBackupFile -InputFile $encryptedPath -OutputFile $plainSnapshot `
            -KeyFile $BackupKeyFile -Force
        if ($decrypted.bytes -ne [int64]$manifest.bytes) {
            throw "Qdrant decrypted snapshot size mismatch: expected=$($manifest.bytes) actual=$($decrypted.bytes)"
        }
        $expectedSha = ([string]$manifest.sha256).ToLowerInvariant()
        if ($decrypted.sha256.ToLowerInvariant() -ne $expectedSha) {
            throw 'Qdrant decrypted snapshot SHA-256 does not match manifest'
        }

        $upload = Invoke-RestMethod -Method Post `
            -Uri "$base/collections/$tempCollection/snapshots/upload?priority=snapshot" `
            -Headers $headers -Form @{ snapshot = Get-Item -LiteralPath $plainSnapshot } -TimeoutSec 1800
        if (-not $upload.result) { throw 'Qdrant snapshot upload did not return result=true' }
        $collectionCreated = $true

        $expectedPoints = [int64]$manifest.points
        $deadline = (Get-Date).AddMinutes(20)
        $restoredPoints = $null
        do {
            $info = Invoke-RestMethod -Uri "$base/collections/$tempCollection" -Headers $headers -TimeoutSec 60
            $restoredPoints = [int64]$info.result.points_count
            if ($restoredPoints -eq $expectedPoints) { break }
            Start-Sleep -Seconds 2
        } while ((Get-Date) -lt $deadline)
        if ($restoredPoints -ne $expectedPoints) {
            throw "Qdrant restored point count mismatch: expected=$expectedPoints actual=$restoredPoints"
        }

        return [ordered]@{
            backup = $encryptedPath
            manifest = $manifestFile.FullName
            encryptedBytes = (Get-Item -LiteralPath $encryptedPath).Length
            decryptedSha256 = $decrypted.sha256
            expectedPoints = $expectedPoints
            restoredPoints = $restoredPoints
            restoredStatus = $info.result.status
        }
    } catch {
        $bodyFailure = $_
        throw
    } finally {
        $cleanupError = $null
        if ($collectionCreated) {
            try {
                Invoke-RestMethod -Method Delete -Uri "$base/collections/$tempCollection" `
                    -Headers $headers -TimeoutSec 300 | Out-Null
                $status = 0
                for ($i = 0; $i -lt 60; $i++) {
                    $status = (Invoke-WebRequest -Uri "$base/collections/$tempCollection" -Headers $headers `
                        -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
                    if ($status -eq 404) { break }
                    Start-Sleep -Seconds 1
                }
                if ($status -ne 404) { throw "Temporary Qdrant collection still exists: $tempCollection" }
            } catch {
                $cleanupError = $_.Exception.Message
                Write-DrillLog "WARNING: Qdrant temporary collection cleanup failed: $cleanupError"
            }
        }
        Remove-WorkTree $qdrantWork
        if ($cleanupError -and -not $bodyFailure) { throw "Qdrant cleanup failed: $cleanupError" }
    }
}

function Invoke-MediaArchiveDrill {
    $archiveDir = Join-Path $RepoRoot 'backups\media-archive'
    $manifestFile = Get-ChildItem -LiteralPath $archiveDir -Filter 'media-data-*.manifest.json' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $manifestFile) { throw 'No media archive manifest found' }
    $manifest = Get-Content -LiteralPath $manifestFile.FullName -Raw | ConvertFrom-Json
    $encryptedPath = Join-Path $archiveDir $manifest.archive
    if (-not (Test-Path -LiteralPath $encryptedPath)) { throw "Media archive not found: $encryptedPath" }

    $mediaWork = Join-Path $script:DrillWorkDir 'media'
    New-Item -ItemType Directory -Path $mediaWork -Force | Out-Null
    $plainTar = Join-Path $mediaWork 'media-data.tar'
    $tarExe = Join-Path $env:SystemRoot 'System32\tar.exe'
    if (-not (Test-Path -LiteralPath $tarExe)) { throw "tar.exe not found: $tarExe" }
    try {
        $drive = [IO.DriveInfo]::new((Split-Path -Qualifier $encryptedPath))
        $requiredBytes = [int64]([int64]$manifest.sourceBytes * 1.10 + 2GB)
        if ($drive.AvailableFreeSpace -lt $requiredBytes) {
            throw "Insufficient free space for media drill: need=$requiredBytes free=$($drive.AvailableFreeSpace)"
        }

        $decrypted = Unprotect-QqaiBackupFile -InputFile $encryptedPath -OutputFile $plainTar `
            -KeyFile $BackupKeyFile -Force
        $sizeCheck = 'legacy-manifest-not-recorded'
        if ($null -ne $manifest.archiveTarBytes) {
            if ($decrypted.bytes -ne [int64]$manifest.archiveTarBytes) {
                throw "Media archive tar size mismatch: expected=$($manifest.archiveTarBytes) actual=$($decrypted.bytes)"
            }
            $sizeCheck = 'matched-manifest'
        }

        $entries = @(& $tarExe -tf $plainTar)
        $tarCode = $LASTEXITCODE
        if ($tarCode -ne 0) { throw "tar -tf failed with exit=$tarCode" }
        $fileEntries = @($entries | Where-Object {
            $_ -and -not $_.EndsWith('/') -and -not $_.EndsWith('\')
        })
        if ($fileEntries.Count -ne [int]$manifest.sourceFiles) {
            throw "Media archive file count mismatch: expected=$($manifest.sourceFiles) actual=$($fileEntries.Count)"
        }
        if (-not ($entries -match '^media(?:/|\\)')) { throw 'Media archive has no media/ entries' }
        if (-not ($entries -match '^data(?:/|\\)')) { throw 'Media archive has no data/ entries' }

        return [ordered]@{
            backup = $encryptedPath
            manifest = $manifestFile.FullName
            encryptedBytes = (Get-Item -LiteralPath $encryptedPath).Length
            plaintextBytes = $decrypted.bytes
            plaintextSha256 = $decrypted.sha256
            sizeCheck = $sizeCheck
            manifestSourceBytes = [int64]$manifest.sourceBytes
            expectedFiles = [int]$manifest.sourceFiles
            listedFiles = $fileEntries.Count
            tarEntries = $entries.Count
        }
    } finally {
        Remove-WorkTree $mediaWork
    }
}

function Invoke-AssetDrill {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][scriptblock]$Body
    )
    $started = Get-Date
    Write-DrillLog "START asset=$Name"
    try {
        $details = & $Body
        $elapsed = [math]::Round(((Get-Date) - $started).TotalSeconds, 1)
        Write-DrillLog "PASS asset=$Name elapsed=${elapsed}s"
        return [pscustomobject]@{
            asset = $Name
            success = $true
            elapsedSeconds = $elapsed
            error = $null
            details = $details
        }
    } catch {
        $elapsed = [math]::Round(((Get-Date) - $started).TotalSeconds, 1)
        Write-DrillLog "FAIL asset=$Name elapsed=${elapsed}s error=$($_.Exception.Message)"
        return [pscustomobject]@{
            asset = $Name
            success = $false
            elapsedSeconds = $elapsed
            error = $_.Exception.Message
            details = $null
        }
    }
}

function Send-DrillAlert {
    param([Parameter(Mandatory)][string]$Text)
    if (-not $WebhookUrl) { return $false }
    $body = @{ text = $Text } | ConvertTo-Json -Depth 3
    try {
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType 'application/json' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 15 | Out-Null
        Write-DrillLog 'Failure alert webhook delivered'
        return $true
    } catch {
        Write-DrillLog "Failure alert webhook failed: $($_.Exception.Message)"
        return $false
    }
}

$repo = (Resolve-Path -LiteralPath $RepoRoot).Path
$cfg = Read-DotEnv (Join-Path $repo 'backend\.env')
if (-not $QdrantUrl) { $QdrantUrl = $cfg['KB_QDRANT_URL'] }
if (-not $QdrantApiKey) { $QdrantApiKey = $cfg['KB_QDRANT_API_KEY'] }
if (-not $WebhookUrl) { $WebhookUrl = $cfg['OPS_ALERT_WEBHOOK'] }
if (-not $WorkRoot) { $WorkRoot = Join-Path $repo 'backups\restore-drills' }
$WorkRoot = [IO.Path]::GetFullPath($WorkRoot)
if (-not (Test-Path -LiteralPath $BackupKeyFile)) { throw "Backup key not found: $BackupKeyFile" }

$logDir = Join-Path $repo 'backups\logs'
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
New-Item -ItemType Directory -Path $WorkRoot -Force | Out-Null
$script:WorkRoot = $WorkRoot
$script:LogFile = Join-Path $logDir ('disaster-recovery-drill-' + (Get-Date -Format 'yyyyMMdd') + '.log')
if ($WorkRetentionDays -gt 0) {
    Get-ChildItem -LiteralPath $WorkRoot -Directory -ErrorAction SilentlyContinue |
        Where-Object {
            $_.Name -match '^\d{8}-\d{6}$' -and
            $_.LastWriteTime -lt (Get-Date).AddDays(-$WorkRetentionDays)
        } |
        ForEach-Object {
            try {
                Remove-WorkTree $_.FullName
                Write-DrillLog "Removed stale drill work directory: $($_.FullName)"
            } catch {
                Write-DrillLog "WARNING: failed to remove stale drill work directory $($_.FullName): $($_.Exception.Message)"
            }
        }
}
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$script:DrillWorkDir = Join-Path $WorkRoot $stamp
New-Item -ItemType Directory -Path $script:DrillWorkDir -Force | Out-Null
$startedAt = Get-Date

$disabledCount = @(
    [bool]$SkipMysql,
    [bool]$SkipQdrant,
    [bool]$SkipRedis,
    [bool]$SkipMediaArchive
).Where({ $_ }).Count
if ((4 - $disabledCount) -eq 0) { throw 'All disaster recovery drill assets are disabled' }

Write-DrillLog "Disaster recovery drill started; repo=$repo work=$script:DrillWorkDir"
$results = [System.Collections.Generic.List[object]]::new()
$workCleanupOk = $false
$workCleanupError = $null
try {
    if (-not $SkipMysql) {
        $results.Add((Invoke-AssetDrill -Name 'mysql' -Body { Invoke-MysqlDrill }))
    }
    if (-not $SkipQdrant) {
        $results.Add((Invoke-AssetDrill -Name 'qdrant' -Body { Invoke-QdrantDrill }))
    }
    if (-not $SkipRedis) {
        $results.Add((Invoke-AssetDrill -Name 'redis' -Body { Invoke-RedisDrill }))
    }
    if (-not $SkipMediaArchive) {
        $results.Add((Invoke-AssetDrill -Name 'media-config-archive' -Body { Invoke-MediaArchiveDrill }))
    }
} finally {
    try {
        Remove-WorkTree $script:DrillWorkDir
        $workCleanupOk = -not (Test-Path -LiteralPath $script:DrillWorkDir)
    } catch {
        $workCleanupError = $_.Exception.Message
        Write-DrillLog "WARNING: drill work area cleanup failed: $workCleanupError"
    }
}

$finishedAt = Get-Date
$failed = @($results | Where-Object { -not $_.success })
$success = ($failed.Count -eq 0 -and $workCleanupOk)
$summary = [ordered]@{
    drill = 'all-assets-disaster-recovery'
    startedAt = $startedAt.ToString('o')
    finishedAt = $finishedAt.ToString('o')
    elapsedSeconds = [math]::Round(($finishedAt - $startedAt).TotalSeconds, 1)
    success = $success
    assets = @($results)
    failedAssets = @($failed | ForEach-Object { $_.asset })
    workCleanupOk = $workCleanupOk
    workCleanupError = $workCleanupError
    keyFingerprint = Get-QqaiBackupKeyFingerprint $BackupKeyFile
    alertConfigured = [bool]$WebhookUrl
    alertAttempted = $false
    alertDelivered = $false
}

if (-not $success) {
    $failureText = ($failed | ForEach-Object { "$($_.asset): $($_.error)" }) -join '; '
    if (-not $failureText) { $failureText = "work cleanup: $workCleanupError" }
    $summary.alertAttempted = [bool]$WebhookUrl
    if ($WebhookUrl) {
        $summary.alertDelivered = Send-DrillAlert -Text "[qqai disaster-recovery-drill] $stamp failed: $failureText"
    }
} elseif (-not $WebhookUrl) {
    Write-DrillLog 'WARNING: OPS_ALERT_WEBHOOK is not configured; future failures will only be visible in the task result and log'
}

$reportJson = $summary | ConvertTo-Json -Depth 10
$reportPath = Join-Path $logDir "disaster-recovery-drill-$stamp.json"
$reportJson | Set-Content -LiteralPath $reportPath -Encoding UTF8
$reportJson | Set-Content -LiteralPath (Join-Path $logDir 'disaster-recovery-drill-latest.json') -Encoding UTF8
Write-DrillLog "Disaster recovery drill finished; success=$success report=$reportPath"

Get-ChildItem -LiteralPath $logDir -Filter 'disaster-recovery-drill-*.log' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue
Get-ChildItem -LiteralPath $logDir -Filter 'disaster-recovery-drill-*.json' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -ne 'disaster-recovery-drill-latest.json' -and $_.LastWriteTime -lt (Get-Date).AddDays(-$LogRetentionDays) } |
    Remove-Item -Force -ErrorAction SilentlyContinue

Write-Output $reportJson
if (-not $success) { exit 1 }
exit 0
