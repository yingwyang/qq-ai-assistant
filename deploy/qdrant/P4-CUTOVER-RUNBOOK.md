# P4 生产退役切换手册

本手册只在 `p4-readiness.ps1` 通过后执行。默认禁止提前删列，也不要通过手工执行 V10 来绕过 Flyway。

## 1. 门禁与预检

```powershell
.\deploy\qdrant\p4-readiness.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env `
  -RequiredDays 14
.\deploy\qdrant\p4-cutover-preflight.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

两个命令都必须返回 0。预检报告写入 `qdrant-runtime\p4-cutover-preflight-latest.json`。门禁未通过时只处理 blocker，不进入后续步骤。

预检还会确认 Embedding `8099` 已完成模型预热、Qdrant Alias 指向目标 Collection、后端 `8081` 健康，以及运行时盘至少有 10 GiB 可用空间。

## 2. 冻结与现场备份

只停止 qq-ai-assistant 后端 `8081`，不要停止 DSH 或前端静态服务。后端停止后依次执行：

```powershell
pwsh .\backend\scripts\db-backup.ps1 -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant `
  -OutDir D:\ai\Documents\qq-web\backups\vector-p4 -Verify
.\deploy\qdrant\backup-snapshot.ps1 -RuntimeDir D:\ai\Documents\qq-web\qdrant-runtime
```

要求：

- MySQL 备份恢复演练全部表行数一致。
- Qdrant 快照 API checksum 与导出文件 SHA-256 一致。
- 记录备份文件、快照文件名、MySQL 行数、Qdrant 点数。

## 3. 构建与切换顺序

V10 是 Flyway 迁移，正确顺序是由 P4 jar 启动时执行，不得先手工删列再启动 Flyway。

1. 在 P4 分支执行 `mvn -q test` 和 `mvn -q -DskipTests package`。
2. 确认 P4 jar 与预检报告中的文件一致。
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

只有在验收失败时执行。切换前已经停服并生成完整 MySQL 备份，因此回滚不丢切换期间的新消息。

1. 停止 P4 后端。
2. 保存 P4 现场日志和 Flyway 状态。
3. 从切换前 MySQL 备份恢复 `qq_chat`。
4. 部署切换前的主线 jar。
5. 启动后端，确认健康、登录、消息写入和检索正常。
6. 保留 Qdrant 数据与快照，不删除任何真实消息。

## 7. 成功后收口

验收全部通过后，才合并 `p4/retire-mysql-vector` 到 `main` 并推送 `origin/main`。随后更新向量数据库管理计划中的 P4 验收记录和最终提交号。
