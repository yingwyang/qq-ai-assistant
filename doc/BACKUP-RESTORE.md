# 数据库备份与恢复

> 目标：任何一次误删、迁移失败或磁盘故障，都能在可接受时间内回到最近一次一致状态。
> 脚本：`backend/scripts/db-backup.ps1`；备份目录：仓库根 `backups/`（已加入 `.gitignore`）。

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
- 产物：`backups/qq_chat-<yyyyMMdd-HHmmss>.sql` + 同名 `.sha256`。
- 自动清理超过保留份数的旧备份（只清理本脚本生成的本库备份）。

## 2. 定时任务

已注册（`backend/scripts/install-scheduled-tasks.ps1`，可重复执行覆盖同名任务）：

| 任务名 | 时间 | 动作 | 下次运行（2026-12-15 12:00 查询） |
|---|---|---|---|
| `qqai-db-backup` | 每日 03:30 | `db-backup.ps1 -Keep 14` | 2026-12-16 03:30 |
| `qqai-media-backup` | 每日 03:50 | `backup-media.ps1` | 2026-12-16 03:50 |
| `qqai-restore-drill` | 每周日 04:30 | `run-restore-drill.ps1`（内部 `db-backup.ps1 -Verify`，失败发 webhook） | 2026-12-20 04:30 |
| `qqai-redis-backup` | 每日 04:10 | `backup-redis.ps1`（`redis-cli --rdb`，保留 14 份） | 2026-12-16 04:10 |
| `qqai-healthcheck` | 每 10 分钟 | `run-healthcheck.ps1` | 立即开始，循环 |

> 上述 5 个任务均由 `install-scheduled-tasks.ps1` 通过 `wscript.exe` + `qqai-launcher\run-hidden.vbs` 隐藏启动 pwsh（任务 `Hidden=True`），不会在桌面闪控制台窗口；健康检查实测 `LastTaskResult=0`。看门狗任务 `qqai-watchdog` 是独立安装的任务且默认禁用。

### Redis 快照备份

- 脚本：`backend/scripts/backup-redis.ps1`；Redis 在 `D:\Redis`（`127.0.0.1:6379`），数据同时有 AOF（`D:\Redis\data\appendonlydir`）与 RDB。
- 用 `redis-cli --rdb` 让服务端触发快照并传到 `backups/redis/dump-<yyyyMMdd-HHmmss>.rdb`；校验非空、前 5 字节为 `REDIS`，输出 SHA-256，保留 14 天。
- 已实测（2026-12-15）：生成 `dump-20261215-164500.rdb`（602 字节，6 个 key）；复制为临时实例（端口 6380）的 `dump.rdb` 后用 `D:\Redis\redis-server.exe` 启动，`PING=PONG`、`DBSIZE=6`、6 个 `qqai:jwt:blacklist:*` 全部存在；随后关闭并删除临时实例。
- 计划任务 `qqai-redis-backup` 已触发：`LastTaskResult=0`，生成 `dump-20261215-164613.rdb`。
- 注意：备份文件含 JWT 黑名单等运行态 key，落在本机 `backups/`（gitignore，未加密）；恢复 Redis 时把文件放到 `D:\Redis\data` 并以 `dbfilename` 对应名称启动即可。

任务以当前用户交互式登录身份运行（不需要保存密码）。手工触发一次验证：

```powershell
Start-ScheduledTask -TaskName 'qqai-db-backup'
Get-ScheduledTaskInfo -TaskName 'qqai-db-backup'   # LastTaskResult=0
```

已实测触发：`qqai-db-backup` 结果 0（605.9 MB，约 7 秒）；`qqai-media-backup` 结果 0（11403 个文件 / 9245.8 MB，robocopy=0）；`qqai-healthcheck` 结果 0，日志写入 `backups/logs/health-20261215.log`；`qqai-restore-drill` 结果 0（备份 + 恢复到临时库 + **33 张表行数全部一致**，约 50 秒，日志 `backups/logs/restore-drill-20261215.log`）。

### 失败告警

`run-healthcheck.ps1` 与 `run-restore-drill.ps1` 失败（退出码非 0）时，会读取 `backend/.env` 的 `OPS_ALERT_WEBHOOK`（也可用 `-WebhookUrl` 覆盖），POST JSON：

```json
{ "text": "[qqai restore-drill] 2026-12-15 14:20:08 exit=1\n...输出末尾 1500 字..." }
```

实测（2026-12-15）：停掉后端点，用本地 mock 接收端验证 `run-healthcheck.ps1` 退出码 1 且收到含 `FAIL backend` 的 POST；后端恢复后退出码 0、不再发送。未配置 `OPS_ALERT_WEBHOOK` 时不发送、只写日志。

原来的 `qqai-watchdog` 任务保持 **Disabled**，不会被这些脚本重新启用。

## 3. 媒体与运行时配置备份

数据库备份不包含上传的图片/语音/文件与运行时配置，单独用 `backup-media.ps1`：

```powershell
pwsh backend/scripts/backup-media.ps1
```

- `backend/uploads` → `backups/media`（robocopy `/MIR` 增量镜像）
- `backend/data` → `backups/data`
- 日志：`backups/logs/media-backup-<时间戳>.log`
- 实测（2026-12-15）：uploads 11,403 个文件 / 9,245.8 MB；data 7 个文件；镜像后磁盘剩余 68.3 GB

注意：`/MIR` 是镜像而非多版本，源端删除会同步到备份端；上传的媒体基本不可变，所以接受这个取舍。需要“历史版本”时应在对象存储侧开版本化。

## 4. 恢复演练结果（2026-12-15）

| 项 | 结果 |
|---|---|
| 备份文件 | `qq_chat-20261215-104023.sql`，605.9 MB |
| SHA-256 | `F7A0D2E06F5B1005FE24BE45E34B1BE65EECA5D6052668049C0B9D35947A661E` |
| 恢复目标 | 临时库 `qq_chat_restore_20261215-104023` |
| 核对 | **31 张表 COUNT(*) 全部一致** |
| 总耗时 | 51 秒（备份 + 恢复 + 核对） |
| 清理 | 核对后自动删除临时库 |

结论：RTO 约 1 分钟内（791 MB 库、本机 SSD）；实际灾难恢复还需加上停服、回滚版本、验证业务的时间。

## 5. 恢复步骤

```powershell
# 1) 停后端，避免恢复期间继续写入
Get-NetTCPConnection -State Listen -LocalPort 8081 | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }

# 2) 先保住现场：把当前库再导一份到 backups/incident（即使已损坏，也便于事后分析）
pwsh backend/scripts/db-backup.ps1 -OutDir backups/incident

# 3) 重建空库并导入（库名必须与 DB_URL 一致；上一步已留现场备份）
mysql -h 127.0.0.1 -u root -e "DROP DATABASE qq_chat; CREATE DATABASE qq_chat CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
cmd /c "mysql -h 127.0.0.1 -u root --default-character-set=utf8mb4 qq_chat < backups\qq_chat-YYYYMMDD-HHmmss.sql"

# 4) 校验
mysql -h 127.0.0.1 -u root -D qq_chat -e "SELECT COUNT(*) FROM messages; SELECT * FROM flyway_schema_history;"

# 5) 启动后端并检查 /api/system/health
```

注意：

- 导入前确认 `flyway_schema_history` 随备份一起恢复；若备份来自 Flyway 启用前的旧版本，首次启动会按基线自动补记录。
- 恢复后如果代码版本比备份新，先启动一次让 Flyway 应用缺失的迁移（见 `doc/DB-MIGRATIONS.md`）。

## 6. 覆盖范围与缺口

| 内容 | 是否覆盖 | 说明 |
|---|---|---|
| MySQL 业务数据（消息、用户、积分、订单等） | ✅ | `db-backup.ps1`，保留 14 份、带 SHA-256 |
| `flyway_schema_history` | ✅ | 随库导出 |
| `backend/uploads/` 媒体文件（图片/语音/文件） | ✅ | `backup-media.ps1` 每日镜像（单份，无历史版本） |
| `backend/data/application-override.properties` 等运行时配置 | ✅ | 同上（`backups/data`） |
| 仓库代码 | ✅（另） | git 本地提交 |
| 异地副本 | ❌ | 备份与源在同一块磁盘，磁盘坏会一起丢 |
| 备份加密 | ❌ | 备份含用户 QQ、聊天内容，当前明文落盘 |

磁盘占用：单份数据库备份 605.9 MB × 保留 14 ≈ 8.5 GB；媒体镜像 9.2 GB；2026-12-15 12:00 剩余 68.3 GB。按 `-Keep` 与业务增长调整。

## 7. 待补

- 异地副本（复制到另一块盘/对象存储/另一台机器）
- 备份加密（库内含用户 QQ、聊天内容）
- 恢复演练失败时主动告警（目前只能看任务结果或 `backups/logs/`）

备份安全与灾备升级的分阶段计划见 [BACKUP-SECURITY-PLAN.md](BACKUP-SECURITY-PLAN.md)。P0 只读盘点命令：

```powershell
pwsh backend/scripts/backup-inventory.ps1
```

报告写入 `backups/logs/backup-inventory-latest.json`，包含 MySQL/Qdrant/Redis 完整性、媒体与配置镜像、计划任务状态，并明确标注当前尚未加密、尚无第二副本。

## 8. 备份加密与密钥

加密格式和工具见 [BACKUP-SECURITY-PLAN.md](BACKUP-SECURITY-PLAN.md)。生产密钥默认位于：

```text
D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key
```

密钥不在 `backups\` 下，也不会随备份复制。必须把密钥另存到离线介质；没有密钥无法恢复加密备份。日常可只查看非敏感指纹：

```powershell
pwsh backend/scripts/backup-key.ps1 -Action Fingerprint
```

P1 阶段尚未自动替换现有明文备份。后续接入后仍会保留现有明文备份，直到完成恢复演练和约定保留期。

P2 起 MySQL、Qdrant、Redis 备份默认同时生成 `.qqbak`，媒体/配置可通过 `backup-media-archive.ps1` 生成加密 tar 归档。原明文仍保留；迁移前没有 `.qqbak` 的旧备份不会被新保留策略自动删除。

P3 第二副本：

```powershell
pwsh backend/scripts/backup-replica.ps1
```

默认复制到 `C:\QQAI-Backup-Replica`，只复制加密资产，不复制密钥。C/D 同属本机，因此报告会明确 `offsiteVerified=false`；真正异地仍需另一台机器、外接盘或对象存储。
