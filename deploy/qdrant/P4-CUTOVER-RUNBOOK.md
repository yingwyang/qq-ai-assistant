# P4 生产退役切换手册

先按[演练说明](../../doc/P4-CUTOVER-REMINDER.md)完成候选包构建、独立 MySQL 恢复和 Flyway 验证。使用 PowerShell 7.2+，从候选工作区运行下列命令。生产操作须单独获批，不手工执行 V10。

## 1. 门禁与预检

```powershell
.\deploy\qdrant\p4-readiness.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env `
  -RequiredDays 14
if ($LASTEXITCODE) { throw '稳定期门禁未通过' }
.\deploy\qdrant\p4-cutover-preflight.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

两个命令都必须返回 0。预检报告写入 `qdrant-runtime\p4-cutover-preflight-latest.json`。门禁未通过时只处理 blocker，不进入后续步骤。

预检还会确认 Embedding `8099` 已完成模型预热、Qdrant Alias 指向目标 Collection、后端 `8081` 健康，以及运行时盘至少有 10 GiB 可用空间。

## 2. 冻结与现场备份

获得人工批准后，先阻断消息入口和其他写入，排空在途任务，保持后端健康可查。用上面的预检命令附加 `-CaptureBaseline`，确认返回 0 且 `p4-cutover-baseline.json` 的时间和 jar 哈希属于本次窗口。普通检查与失败的预检不会更新基线。暂停可能重启后端的看门狗并记录原状态，停止后端 8081，保持写入隔离直至验收或回滚完成。然后执行现场备份。

```powershell
pwsh .\backend\scripts\db-backup.ps1 -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant `
  -OutDir D:\ai\Documents\qq-web\backups\vector-p4 -Verify
if ($LASTEXITCODE) { throw 'MySQL 现场备份或验证失败' }
.\deploy\qdrant\backup-snapshot.ps1 -RuntimeDir D:\ai\Documents\qq-web\qdrant-runtime -NoRestart
```

要求：

- MySQL 备份恢复演练全部表行数一致。
- Qdrant 快照 API checksum 与导出文件 SHA-256 一致。
- 记录备份文件、快照文件名、MySQL 行数、Qdrant 点数。

## 3. 构建与切换顺序

V10 是 Flyway 迁移，正确顺序是由 P4 jar 启动时执行，不得先手工删列再启动 Flyway。

1. 保存原主线 jar 及配置。整个维护窗口使用已演练的候选包，禁止临时重新构建。
2. 用 `Get-FileHash` 确认 P4 jar 的 SHA-256 与切换基线的 `jarSha256` 一致。
3. 保持后端停止，将 P4 jar 部署到生产启动路径。
4. 启动 P4 jar，等待 `8081/api/system/health` 返回 `ok`。
5. 确认 `flyway_schema_history` 已记录 V10，`message_embedding.vector` 已不存在。

## 4. 表空间回收

应用健康后执行 `OPTIMIZE TABLE message_embedding`。该操作会重建表；执行前后都记录 `information_schema.innodb_tablespaces.file_size`，以实际表空间为准。

## 5. 切换验收

先运行只读验收器，再人工核对查询语义：

```powershell
.\deploy\qdrant\p4-post-cutover-verify.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

验收器会比较切换前 `p4-cutover-baseline.json`，检查 V10、关键列、行数/文本、Outbox、Qdrant 点数、Alias、群/账号对账和 8081 健康。

- MySQL `message_embedding` 行数和切片文本总量与停服备份一致。
- Qdrant Collection 点数、每群计数、每账号计数与 MySQL 当前模型切片一致。
- Outbox backlog 和 FAILED 为 0。
- `GET /api/kb/vector-shadow` 显示 Qdrant enabled/available。
- 新消息能完成保存、索引和 Qdrant 查询；撤回/删除能传播到 Qdrant。
- 临时停止 Qdrant 时检索自动降级关键词，恢复后重新使用 Qdrant。
- 表空间实际回收，消息主链无持续错误。

## 6. 回滚

验收失败时继续保持入口隔离，先确认备份之后是否出现新写入。若已产生新数据，保留现场并制定增量恢复方案，禁止直接覆盖。确认不存在新增写入后按以下顺序恢复。

1. 停止 P4 后端。
2. 保存 P4 现场日志和 Flyway 状态。
3. 从切换前 MySQL 备份恢复 `qq_chat`。
4. 部署切换前的主线 jar。
5. 启动后端，确认健康、登录、消息写入和检索正常。
6. 保留 Qdrant 数据与快照，不删除任何真实消息。

## 7. 成功后收口

验收通过或回滚验证通过后，按记录恢复看门狗与写入入口，核对新消息和积压。生产切换成功后再安排合并与发布，更新向量数据库管理计划中的 P4 验收记录和最终提交号。
