# 备份、恢复与灾备演练

> 目标：误删、迁移失败、磁盘故障或机器损坏后，都能用经过校验的备份恢复 MySQL、Qdrant、Redis、媒体与运行时配置。
> 备份目录：仓库根 `backups/`（已加入 `.gitignore`）。加密资产同时复制到可配置的第二目标。

## 1. 一键备份

```powershell
# 只备份
pwsh backend/scripts/db-backup.ps1

# 备份 + 恢复演练（建临时库、导入、逐表核对行数、删临时库）
pwsh backend/scripts/db-backup.ps1 -Verify

# 保留最近 30 份（默认 14）
pwsh backend/scripts/db-backup.ps1 -Keep 30
```

脚本行为：

- 从 `backend/.env` 读取 `DB_URL` / `DB_USERNAME` / `DB_PASSWORD`，密码只通过 `MYSQL_PWD` 传给客户端，不出现在命令行与日志。
- `mysqldump --single-transaction --quick --routines --triggers --events --no-tablespaces`：InnoDB 下保证一致性快照，不锁表。
- 产物：`backups/qq_chat-<yyyyMMdd-HHmmss>.sql`、同名 `.sha256`、`.sql.qqbak` 与 `.qqbak.sha256`。
- `-Verify` 会建临时库恢复、逐表核对行数，并解密加密副本做哈希往返校验；无论成功失败都会清理临时库。
- 自动清理超过保留份数的旧备份（只清理本脚本生成的本库备份）。

## 2. 定时任务

已注册（`backend/scripts/install-scheduled-tasks.ps1`，可重复执行覆盖同名任务）：

| 任务名 | 时间 | 动作 |
|---|---|---|
| `qqai-db-backup` | 每日 03:30 | `db-backup.ps1 -Keep 14`，生成加密副本 |
| `qqai-media-backup` | 每日 03:50 | 媒体/配置增量镜像 |
| `qqai-redis-backup` | 每日 04:10 | `redis-cli --rdb`，生成加密副本 |
| `qqai-backup-ops` | 每日 05:15 | 复制四类加密资产到第二目标并做浅盘点 |
| `qqai-restore-drill` | 每周日 04:30 | MySQL 备份 + 临时库恢复 + 逐表核对 |
| `qqai-media-archive` | 每周日 04:55 | 生成媒体/配置加密 tar 归档，保留 2 份 |
| `qqai-backup-deep-audit` | 每周日 06:00 | 深校验媒体 HMAC/SHA-256，并核对第二副本内容哈希 |
| `qqai-disaster-recovery-drill` | 每月 1 日 08:00 | MySQL、Qdrant、Redis、媒体配置全资产恢复演练 |
| `qqai-healthcheck` | 每 10 分钟 | 业务、队列、RAG pending、sidecar 和磁盘健康检查 |

> 任务通过 `wscript.exe` + `qqai-launcher\run-hidden.vbs` 隐藏启动 pwsh，设置 `Hidden=True`、`StartWhenAvailable=True`、`MultipleInstances=IgnoreNew`，不会在桌面弹出控制台。

### Redis 快照备份

- 脚本：`backend/scripts/backup-redis.ps1`；Redis 在 `D:\Redis`（`127.0.0.1:6379`），数据同时有 AOF（`D:\Redis\data\appendonlydir`）与 RDB。
- 用 `redis-cli --rdb` 让服务端触发快照并传到 `backups/redis/dump-<yyyyMMdd-HHmmss>.rdb`；校验非空、前 5 字节为 `REDIS`，输出 SHA-256，并生成 `.rdb.qqbak` 加密副本。
- 已实测（2026-12-15）：生成 `dump-20261215-164500.rdb`（602 字节，6 个 key）；复制为临时实例（端口 6380）的 `dump.rdb` 后用 `D:\Redis\redis-server.exe` 启动，`PING=PONG`、`DBSIZE=6`、6 个 `qqai:jwt:blacklist:*` 全部存在；随后关闭并删除临时实例。
- 计划任务 `qqai-redis-backup` 已触发：`LastTaskResult=0`，生成 `dump-20261215-164613.rdb`。
- 备份含 JWT 黑名单等运行态 key。明文仅作为迁移过渡保留在 gitignore 的 `backups/` 下；复制到第二副本的是加密文件。

任务以当前用户交互式登录身份运行（不需要保存密码）。手工触发一次验证：

```powershell
Start-ScheduledTask -TaskName 'qqai-db-backup'
Get-ScheduledTaskInfo -TaskName 'qqai-db-backup'   # LastTaskResult=0
```

2026-12-21 实测：`qqai-db-backup` 单份备份 1350.2 MB；`qqai-restore-drill` 恢复到临时库后 **37 张表行数全部一致**，约 117 秒；媒体镜像 21,341 个文件；加密归档、深度盘点与第二副本校验均通过。

### 失败告警

`run-healthcheck.ps1`、`run-restore-drill.ps1`、`run-backup-ops.ps1` 与 `run-disaster-recovery-drill.ps1` 失败（退出码非 0）时，会读取 `backend/.env` 的 `OPS_ALERT_WEBHOOK`（也可用 `-WebhookUrl` 覆盖），POST JSON：

```json
{ "text": "[qqai restore-drill] 2026-12-15 14:20:08 exit=1\n...输出末尾 1500 字..." }
```

当前生产尚未配置 `OPS_ALERT_WEBHOOK`，因此任务失败仍会返回非 0 并写日志，但不会主动推送。代码已用本地 mock 接收端验证失败告警 POST；配置真实 webhook 后无需改任务。

原来的 `qqai-watchdog` 任务保持 **Disabled**，不会被这些脚本重新启用。

## 3. 媒体与运行时配置备份

数据库备份不包含上传的图片/语音/文件与运行时配置，单独用 `backup-media.ps1`：

```powershell
pwsh backend/scripts/backup-media.ps1
```

- `backend/uploads` → `backups/media`（robocopy `/MIR` 增量镜像）
- `backend/data` → `backups/data`
- 日志：`backups/logs/media-backup-<时间戳>.log`
- 加密历史归档：`pwsh backend/scripts/backup-media-archive.ps1 -Keep 2`，产物为 `backups/media-archive/media-data-<时间戳>.tar.qqbak` + manifest。
- 实测（2026-12-21）：媒体镜像 21,341 个文件 / 18.10 GB；data 7 个文件；最新加密 tar 归档源文件 21,348 个、源大小 18.10 GB。

注意：`/MIR` 是镜像而非多版本，源端删除会同步到备份端；上传的媒体基本不可变，所以接受这个取舍。需要“历史版本”时应在对象存储侧开版本化。

## 4. 恢复演练结果（2026-12-21）

每周 MySQL 演练：新备份 `1350.2 MB`，恢复到临时库后 **37 张表 COUNT(*) 全部一致**，加密副本解密后与明文 SHA-256 一致，耗时约 117 秒，临时库自动删除。

每月全资产演练由 `run-disaster-recovery-drill.ps1` 完成：

- MySQL：新加密备份恢复到临时库，逐表核对。
- Qdrant：解密最新快照，通过 HTTP 上传到临时 Collection，点数与 manifest 一致后删除。
- Redis：解密最新 RDB，在随机本地端口启动独立实例，核对 `PING` 与 `DBSIZE` 后关闭。
- 媒体/配置：解密最新 tar，执行完整 `tar -tf`，核对文件数和 `media/`、`data/` 顶层目录后删除明文临时文件。

报告：

```text
backups/logs/disaster-recovery-drill-latest.json
backups/logs/disaster-recovery-drill-<yyyyMMdd-HHmmss>.json
backups/logs/disaster-recovery-drill-<yyyyMMdd>.log
```

2026-12-21 首次定时验收成功：总计 `390.9 s`；MySQL `37` 表一致、Qdrant `199516` 点、Redis `DBSIZE=11`、媒体 tar `21348` 个文件，临时数据已全部清理。

手工执行全部资产或只跑单项：

```powershell
pwsh backend/scripts/run-disaster-recovery-drill.ps1
pwsh backend/scripts/run-disaster-recovery-drill.ps1 -SkipMysql -SkipQdrant -SkipRedis
pwsh backend/scripts/run-disaster-recovery-drill.ps1 -SkipMysql -SkipMediaArchive
```

全资产演练会写出并再次读取约 19 GB 媒体数据，默认只安排每月执行。

## 5. 恢复步骤

先确认密钥指纹和备份 manifest 中的指纹一致；不要把密钥复制进 `backups/`：

```powershell
pwsh backend/scripts/backup-key.ps1 -Action Fingerprint
pwsh backend/scripts/backup-crypto.ps1 -Action Inspect -InputFile backups\qq_chat-YYYYMMDD-HHmmss.sql.qqbak
```

解密到临时目录，校验成功后再导入：

```powershell
pwsh backend/scripts/backup-crypto.ps1 -Action Decrypt `
  -InputFile backups\qq_chat-YYYYMMDD-HHmmss.sql.qqbak `
  -OutputFile backups\restore-stage\qq_chat-restored.sql
```

```powershell
# 1) 停后端，避免恢复期间继续写入
Get-NetTCPConnection -State Listen -LocalPort 8081 | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }

# 2) 先保住现场：把当前库再导一份到 backups/incident（即使已损坏，也便于事后分析）
pwsh backend/scripts/db-backup.ps1 -OutDir backups/incident

# 3) 重建空库并导入（库名必须与 DB_URL 一致；上一步已留现场备份）
mysql -h 127.0.0.1 -u root -e "DROP DATABASE qq_chat; CREATE DATABASE qq_chat CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
cmd /c "mysql -h 127.0.0.1 -u root --default-character-set=utf8mb4 qq_chat < backups\restore-stage\qq_chat-restored.sql"

# 4) 校验
mysql -h 127.0.0.1 -u root -D qq_chat -e "SELECT COUNT(*) FROM messages; SELECT * FROM flyway_schema_history;"

# 5) 启动后端并检查 /api/system/health
```

注意：

- 导入前确认 `flyway_schema_history` 随备份一起恢复；若备份来自 Flyway 启用前的旧版本，首次启动会按基线自动补记录。
- 恢复后如果代码版本比备份新，先启动一次让 Flyway 应用缺失的迁移（见 `doc/DB-MIGRATIONS.md`）。
- 恢复验证成功后，手动删除 `backups\restore-stage\qq_chat-restored.sql`，避免扩散明文。

Qdrant、Redis、媒体/配置的恢复验证可先运行全资产演练；它会使用临时 Collection、临时端口和临时目录，不覆盖生产数据。实际灾难恢复时按 manifest 选择对应 `.qqbak`，解密后导入目标实例，并在服务恢复前核对点数、`DBSIZE` 或 tar 文件数。

## 6. 覆盖范围与缺口

| 内容 | 是否覆盖 | 说明 |
|---|---|---|
| MySQL 业务数据（消息、用户、积分、订单等） | ✅ | `db-backup.ps1`，保留 14 份、带 SHA-256 |
| `flyway_schema_history` | ✅ | 随库导出 |
| `backend/uploads/` 媒体文件（图片/语音/文件） | ✅ | `backup-media.ps1` 每日镜像（单份，无历史版本） |
| `backend/data/application-override.properties` 等运行时配置 | ✅ | 同上（`backups/data`） |
| 仓库代码 | ✅（另） | git 本地提交 |
| Qdrant 向量快照 | ✅ | 加密 `.snapshot.qqbak`，记录点数与 manifest |
| Redis RDB | ✅ | 加密 `.rdb.qqbak`，临时实例恢复验证 |
| 媒体/配置加密归档 | ✅ | `.tar.qqbak`，每周生成并按文件清单校验 |
| 备份加密 | ✅ | `QQBAK001` AES-256-CBC + HMAC-SHA256 |
| 第二副本 | ⚠️ | 已复制到 `C:\QQAI-Backup-Replica`，但仍是同机第二卷 |
| 异地灾备 | ❌ | `offsiteVerified=false`，机器级故障仍会同时丢失 |
| 恢复演练与告警 | ⚠️ | 自动演练和失败退出已实现；生产 webhook 尚未配置 |

磁盘占用：单份数据库备份约 1.35 GB，14 份明文和加密副本会占用数十 GB；媒体镜像约 18.1 GB，加密归档另占约 16.9 GB/份。2026-12-21 检查 D: 剩余约 52.4 GB，必须持续按 `-Keep` 和增长趋势监控。

## 7. 待补

- 提供真正异地介质（另一台机器、外接盘或对象存储），把 `backup-replica.ps1 -TargetRoot` 指向该目标并人工确认 `offsiteVerified=true`。
- 把备份密钥另存一份离线副本；丢失密钥会永久失去加密备份。
- 配置真实 `OPS_ALERT_WEBHOOK`，并触发一次失败演练确认外部告警可达。
- 等迁移观察期和恢复演练稳定后，再单独决定旧明文备份的清理策略；当前自动保留不会删除没有 `.qqbak` 的旧明文备份。

备份安全与灾备升级的分阶段计划见 [BACKUP-SECURITY-PLAN.md](BACKUP-SECURITY-PLAN.md)。P0 只读盘点命令：

```powershell
pwsh backend/scripts/backup-inventory.ps1
```

报告写入 `backups/logs/backup-inventory-latest.json`，包含 MySQL/Qdrant/Redis 完整性、媒体与配置镜像、月演练覆盖、计划任务状态、加密状态、第二副本与告警配置。

## 8. 备份加密与密钥

加密格式和工具见 [BACKUP-SECURITY-PLAN.md](BACKUP-SECURITY-PLAN.md)。生产密钥默认位于：

```text
D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key
```

密钥不在 `backups\` 下，也不会随备份复制。必须把密钥另存到离线介质；没有密钥无法恢复加密备份。日常可只查看非敏感指纹：

```powershell
pwsh backend/scripts/backup-key.ps1 -Action Fingerprint
```

P1 加密格式为 `QQBAK001`：AES-256-CBC + PKCS7 + HMAC-SHA256，先验 HMAC 再解密，大文件按约 1 MiB 流式处理。

P2 起 MySQL、Qdrant、Redis 备份默认同时生成 `.qqbak`，媒体/配置可通过 `backup-media-archive.ps1` 生成加密 tar 归档。原明文仍保留；迁移前没有 `.qqbak` 的旧备份不会被新保留策略自动删除。

P3 第二副本：

```powershell
pwsh backend/scripts/backup-replica.ps1
```

默认复制到 `C:\QQAI-Backup-Replica`，只复制加密资产，不复制密钥。C/D 同属本机，因此报告会明确 `offsiteVerified=false`；真正异地仍需另一台机器、外接盘或对象存储。
