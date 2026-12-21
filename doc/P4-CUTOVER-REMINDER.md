# P4 向量列退役提醒

## 触发时间

`2027-01-04 17:10:00 +08:00`

这是切换基线 `2026-12-21 17:06:31 +08:00` 加 14 天后的首个运维检查时间。提醒触发时先重新执行门禁，不能把“日期到了”当成自动通过。

## 当前基线

- P4 准备分支：`p4/retire-mysql-vector`
- 最近准备提交：`30b6521`
- 切换计划：`frontend/src/docs/development/vector-database-management-plan.md`
- 操作手册：`deploy/qdrant/P4-CUTOVER-RUNBOOK.md`
- 生产向量列：`message_embedding.vector`，提醒前必须仍然存在

## 提醒后按顺序执行

1. 检查门禁：

```powershell
.\deploy\qdrant\p4-readiness.ps1 `
  -RuntimeDir D:\ai\Documents\qq-web\qdrant-runtime `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant `
  -RequiredDays 14
```

2. 门禁返回 0 后执行只读预检：

```powershell
.\deploy\qdrant\p4-cutover-preflight.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

3. 确认后端 `8081`、Embedding `8099`、Qdrant `6333/6334` 健康，Outbox backlog/FAILED 均为 0。
4. 停后端后创建新的 MySQL 备份和 Qdrant 快照，执行 `-Verify` 恢复演练。
5. 严格按 `P4-CUTOVER-RUNBOOK.md` 切换：由 P4 jar 启动时让 Flyway 执行 V10，再执行 `OPTIMIZE TABLE`。
6. 运行 `p4-post-cutover-verify.ps1`，全部通过后才合并 `p4/retire-mysql-vector` 并推送 `origin/main`。

## 停止条件

- `readyForP4=false`
- 最新稳定性检查失败
- Outbox FAILED 非 0
- MySQL/Qdrant 漂移超阈值
- Embedding sidecar 未预热或模型路径不存在
- 新备份或快照校验失败
- 任一切换后验收项失败

出现停止条件时不要执行 V10，不要删除真实消息，也不要为了赶日期跳过恢复演练。
