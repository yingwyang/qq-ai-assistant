#!/usr/bin/env pwsh
# 数据库备份 + 可选恢复演练。
#
# 用法：
#   pwsh backend/scripts/db-backup.ps1                 # 只备份
#   pwsh backend/scripts/db-backup.ps1 -Verify          # 备份后恢复到临时库并逐表核对行数
#   pwsh backend/scripts/db-backup.ps1 -Keep 30         # 保留最近 30 份
#
# 说明：
# - 连接信息从 backend/.env 读取（DB_URL / DB_USERNAME / DB_PASSWORD），不落命令行。
# - 备份文件写到 <repo>/backups/（已在 .gitignore 中忽略），附带 .sha256。
# - -Verify 会在同实例建临时库 qq_chat_restore_<时间戳>，恢复后逐表比较 COUNT(*)，
#   核对完自动删库；不会触碰原库。

[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
    [string]$OutDir,
    [int]$Keep = 14,
    [switch]$Verify,
    [string]$MysqlBin,
    [string]$BackupKeyFile = 'D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key',
    [bool]$Encrypt = $true
)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\BackupCrypto.psm1') -Force
if ($Encrypt -and -not (Test-Path -LiteralPath $BackupKeyFile)) {
    throw "Backup encryption key not found: $BackupKeyFile"
}

function Resolve-MysqlTool {
    param([string]$Name)
    if ($MysqlBin) {
        $p = Join-Path $MysqlBin "$Name.exe"
        if (Test-Path $p) { return $p }
    }
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($root in @(
            'D:\Program Files\MySQL\MySQL Server 9.5\bin',
            'C:\Program Files\MySQL\MySQL Server 8.0\bin',
            'C:\Program Files\MySQL\MySQL Server 8.4\bin')) {
        $p = Join-Path $root "$Name.exe"
        if (Test-Path $p) { return $p }
    }
    throw "找不到 $Name.exe；请用 -MysqlBin 指定 MySQL bin 目录"
}

function Read-DotEnv {
    param([string]$Path)
    $cfg = @{}
    if (-not (Test-Path $Path)) { throw "缺少 $Path" }
    Get-Content $Path | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $cfg[$matches[1]] = $matches[2].Trim()
        }
    }
    return $cfg
}

function Invoke-MysqlScalar {
    param([string]$Mysql, [string]$Db, [string]$Sql)
    $out = & $Mysql "--host=$script:dbHost" "--port=$script:dbPort" "--user=$script:dbUser" `
        '--default-character-set=utf8mb4' '-N' '-B' '-e' $Sql $Db
    if ($LASTEXITCODE -ne 0) { throw "mysql 执行失败: $Sql" }
    return ($out | Select-Object -First 1)
}

$envPath = Join-Path $RepoRoot 'backend\.env'
$cfg = Read-DotEnv -Path $envPath

$dbUrl = $cfg['DB_URL']
$dbHost = '127.0.0.1'
$dbPort = '3306'
$dbName = 'qq_chat'
if ($dbUrl -and $dbUrl -match 'jdbc:mysql://([^:/]+):(\d+)/([^?]+)') {
    $dbHost = $matches[1]
    $dbPort = $matches[2]
    $dbName = $matches[3]
} else {
    if ($cfg['DB_HOST']) { $dbHost = $cfg['DB_HOST'] }
    if ($cfg['DB_PORT']) { $dbPort = $cfg['DB_PORT'] }
    if ($cfg['DB_NAME']) { $dbName = $cfg['DB_NAME'] }
}
$dbUser = if ($cfg['DB_USERNAME']) { $cfg['DB_USERNAME'] } else { 'root' }
$dbPass = $cfg['DB_PASSWORD']
if (-not $dbPass) { throw 'backend/.env 缺少 DB_PASSWORD' }

if (-not $OutDir) { $OutDir = Join-Path $RepoRoot 'backups' }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$mysql = Resolve-MysqlTool 'mysql'
$mysqldump = Resolve-MysqlTool 'mysqldump'

$oldPwd = $env:MYSQL_PWD
$env:MYSQL_PWD = $dbPass
$started = Get-Date
try {
    $stamp = $started.ToString('yyyyMMdd-HHmmss')
    $file = Join-Path $OutDir "$dbName-$stamp.sql"

    $dumpArgs = @(
        "--host=$dbHost", "--port=$dbPort", "--user=$dbUser",
        '--default-character-set=utf8mb4',
        '--single-transaction', '--quick',
        '--routines', '--triggers', '--events',
        '--no-tablespaces', '--set-gtid-purged=OFF',
        '--skip-comments', $dbName
    )
    $cmdLine = '"' + $mysqldump + '" ' + ($dumpArgs -join ' ') + ' > "' + $file + '"'
    & cmd.exe /c $cmdLine
    if ($LASTEXITCODE -ne 0) { throw "mysqldump 失败，退出码 $LASTEXITCODE" }
    if (-not (Test-Path $file) -or (Get-Item $file).Length -lt 1024) {
        throw "备份文件异常：$file"
    }

    $hash = (Get-FileHash -Path $file -Algorithm SHA256).Hash
    "$hash  $(Split-Path $file -Leaf)" | Set-Content -Path "$file.sha256" -Encoding ascii
    $sizeMb = [math]::Round((Get-Item $file).Length / 1MB, 1)
    Write-Host ("[backup] {0}  {1} MB  sha256={2}" -f $file, $sizeMb, $hash)
    $encryptedFile = $null
    if ($Encrypt) {
        $encryptedFile = "$file.qqbak"
        $enc = Protect-QqaiBackupFile -InputFile $file -OutputFile $encryptedFile -KeyFile $BackupKeyFile
        $inspect = Test-QqaiBackupFile -InputFile $encryptedFile -KeyFile $BackupKeyFile
        if (-not $inspect.hmacValid) { throw "Encrypted backup HMAC verification failed: $encryptedFile" }
        "$($enc.sha256)  $(Split-Path $encryptedFile -Leaf)" | Set-Content -Path "$encryptedFile.sha256" -Encoding ascii
        Write-Host ("[encrypt] {0}  {1} MB  sha256={2}" -f $encryptedFile,
            [math]::Round($enc.encryptedBytes / 1MB, 1), $enc.sha256)
    }

    # 保留策略：只清理本脚本生成的本库备份
    $old = Get-ChildItem -Path $OutDir -Filter "$dbName-*.sql" |
        Sort-Object LastWriteTime -Descending | Select-Object -Skip $Keep
    foreach ($f in $old) {
        if (-not (Test-Path -LiteralPath ($f.FullName + '.qqbak'))) {
            Write-Host "[retention] 保留迁移前未加密备份 $($f.Name)"
            continue
        }
        foreach ($companion in @($f.FullName, $f.FullName + '.sha256', $f.FullName + '.qqbak', $f.FullName + '.qqbak.sha256')) {
            Remove-Item $companion -Force -ErrorAction SilentlyContinue
        }
        Write-Host "[retention] 删除旧备份 $($f.Name)"
    }

    if ($Verify) {
        $scratch = "${dbName}_restore_$stamp"
        try {
            Write-Host "[verify] 恢复到临时库 $scratch"
            Invoke-MysqlScalar -Mysql $mysql -Db 'mysql' -Sql "DROP DATABASE IF EXISTS ``$scratch``; CREATE DATABASE ``$scratch`` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;" | Out-Null
            $restoreCmd = '"' + $mysql + '" --host=' + $dbHost + ' --port=' + $dbPort + ' --user=' + $dbUser +
                ' --default-character-set=utf8mb4 "' + $scratch + '" < "' + $file + '"'
            & cmd.exe /c $restoreCmd
            if ($LASTEXITCODE -ne 0) { throw "恢复失败，退出码 $LASTEXITCODE" }

            $tables = & $mysql "--host=$dbHost" "--port=$dbPort" "--user=$dbUser" '-N' '-B' '-e' `
                "SELECT table_name FROM information_schema.tables WHERE table_schema='$dbName' AND table_type='BASE TABLE' ORDER BY table_name" 'mysql'
            $mismatch = 0
            $checked = 0
            foreach ($t in $tables) {
                if ([string]::IsNullOrWhiteSpace($t)) { continue }
                $src = Invoke-MysqlScalar -Mysql $mysql -Db $dbName -Sql "SELECT COUNT(*) FROM ``$t``"
                $dst = Invoke-MysqlScalar -Mysql $mysql -Db $scratch -Sql "SELECT COUNT(*) FROM ``$t``"
                $checked++
                if ($src -ne $dst) {
                    $mismatch++
                    Write-Warning "[verify] $t 行数不一致：原库=$src 恢复库=$dst"
                }
            }
            if ($mismatch -gt 0) { throw "恢复核对失败：$mismatch/$checked 张表行数不一致" }
        } finally {
            Invoke-MysqlScalar -Mysql $mysql -Db 'mysql' -Sql "DROP DATABASE IF EXISTS ``$scratch``;" | Out-Null
        }
        Write-Host "[verify] OK：$checked 张表行数全部一致，临时库已删除"

        if ($Encrypt) {
            $decrypted = Join-Path $OutDir ("restore-check-" + $stamp + '.sql')
            try {
                $null = Unprotect-QqaiBackupFile -InputFile $encryptedFile -OutputFile $decrypted -KeyFile $BackupKeyFile -Force
                $encHash = (Get-FileHash -LiteralPath $decrypted -Algorithm SHA256).Hash
                if ($encHash -ne $hash) { throw 'Encrypted backup decrypt round-trip hash mismatch' }
                Write-Host '[verify] Encrypted backup decrypt round-trip: ok'
            } finally {
                Remove-Item $decrypted -Force -ErrorAction SilentlyContinue
            }
        }
    }

    $elapsed = [math]::Round(((Get-Date) - $started).TotalSeconds, 1)
    Write-Host "[done] 用时 $elapsed s"
} finally {
    $env:MYSQL_PWD = $oldPwd
}
