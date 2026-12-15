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

Windows 任务计划（每天 03:30，示例）：

```powershell
$action = New-ScheduledTaskAction -Execute 'pwsh.exe' `
  -Argument '-NoProfile -File "D:\ai\Documents\qq-web\qq-ai-assistant\backend\scripts\db-backup.ps1" -Keep 14'
$trigger = New-ScheduledTaskTrigger -Daily -At 03:30
Register-ScheduledTask -TaskName 'qqai-db-backup' -Action $action -Trigger $trigger -RunLevel Highest
```

建议再加一条每周日带 `-Verify` 的任务，用来持续验证备份可用，而不是只验证“文件存在”。

## 3. 恢复演练结果（2026-12-15）

| 项 | 结果 |
|---|---|
| 备份文件 | `qq_chat-20261215-104023.sql`，605.9 MB |
| SHA-256 | `F7A0D2E06F5B1005FE24BE45E34B1BE65EECA5D6052668049C0B9D35947A661E` |
| 恢复目标 | 临时库 `qq_chat_restore_20261215-104023` |
| 核对 | **31 张表 COUNT(*) 全部一致** |
| 总耗时 | 51 秒（备份 + 恢复 + 核对） |
| 清理 | 核对后自动删除临时库 |

结论：RTO 约 1 分钟内（791 MB 库、本机 SSD）；实际灾难恢复还需加上停服、回滚版本、验证业务的时间。

## 4. 真实恢复步骤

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

## 5. 覆盖范围与缺口

| 内容 | 是否覆盖 | 说明 |
|---|---|---|
| MySQL 业务数据（消息、用户、积分、订单等） | ✅ | 本脚本 |
| `flyway_schema_history` | ✅ | 随库导出 |
| `backend/uploads/` 媒体文件（图片/语音/文件） | ❌ | 需单独备份目录或对象存储快照 |
| `backend/data/application-override.properties` 等运行时配置 | ❌ | 需单独备份 `backend/data/` |
| 仓库代码 | ✅（另） | git 远端/本地提交 |

媒体与配置的备份建议：与数据库备份同一时间窗，用 `robocopy`/对象存储版本化，保留同样份数。

## 6. 待补

- 异地副本（当前只在本机 `backups/`，磁盘损坏会一起丢）
- 备份加密（库内含用户 QQ、聊天内容）
- 恢复演练自动化到每周任务，并把结果写进日志/告警
