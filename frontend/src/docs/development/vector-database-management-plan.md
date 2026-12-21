---
title: 向量数据库管理与迁移计划
description: message_embedding 的容量治理、Qdrant 无损迁移、同步一致性、切换与旧数据退役
updated: 2026-12-21
---

## 目标

将 MySQL `message_embedding` 从“向量存储 + 全群扫描”调整为：

- MySQL 继续保存消息、切片事实数据和模型元数据，是可审计的事实源。
- Qdrant 保存可重建的 512 维向量索引和检索 Payload。
- 查询按 `group_id + self_qq + model_version` 在 Qdrant 内过滤并做 ANN 召回。
- Qdrant 故障时继续使用 MySQL 关键词检索，不阻断消息主链和 AI 对话。

迁移不重新生成已有向量，不按重复文本直接折叠消息归属，不原地修改 V7/V8，也不删除真实消息。

## 数据边界

Qdrant Collection 使用版本化名称，例如 `qqai_messages_v1_512_cosine`，应用通过稳定别名 `qqai_messages_current` 访问。Point ID 由消息数据库主键和切片序号确定性生成，重复同步保持幂等。

最小 Payload：

- `message_db_id`
- `group_id`
- `self_qq`
- `chunk_index`
- `chunk_text`
- `content_hash`
- `model`
- `model_version`
- `send_time_epoch`

必须为 `group_id`、`self_qq`、`message_db_id`、`model_version` 和 `send_time_epoch` 建立 Payload 索引。

## 阶段计划

| 阶段 | 范围 | 验收 |
| --- | --- | --- |
| P0 安全与生命周期 | 独立 MySQL 备份；归档批量下架向量；失效向量巡检；撤回残留清理 | 备份恢复成功；删除/撤回/归档消息无残留；巡检可重复运行 |
| P1 同步基础 | V9 `kb_vector_sync` Outbox；状态、重试、死信与删除传播 | 新消息幂等 upsert；删除失败可重试；不改 V7/V8 |
| P2 Qdrant 基础 | 单机部署、版本化 Collection、Alias、Payload 索引、快照目录 | 健康检查通过；重启后数据和 Collection 保持 |
| P3 无损迁移 | 从 MySQL 分批解析旧向量并写入 Qdrant；补齐账号、群、时间和模型字段 | 总点数、每群、每账号、维度和缺失切片完全对账 |
| P4 影子与切换 | `VectorStore` 抽象；双查询对比；功能开关；关键词降级 | 零跨群/跨账号泄漏；Top-K 达到约定重合率；可一键回退 |
| P5 运维收口 | 每日对账、指标告警、快照恢复演练、管理员状态与手动修复入口 | 积压、失败、孤儿、延迟和磁盘可观测；恢复演练成功 |
| P6 旧数据退役 | 旧向量列冻结、导出、删除并重建 InnoDB 表 | 稳定期结束；最终回归通过；实际回收旧表空间 |

每个阶段完成测试和验收后单独提交并推送 `origin/main`。

## P0 当前实现

- `KbVectorHealthService` 每 6 小时检查无法对应有效消息的向量，并分批删除已删除、已撤回、已归档或源消息不存在的切片。
- 归档任务在消息标记为 `archived` 后批量下架对应向量；失败不阻断归档和冷备，由巡检继续兜底。
- `GET /api/kb/vector-health` 提供总点数、失效分类、模型/维度不一致和容量 Top 10，仅管理员可用。
- `POST /api/kb/vector-cleanup` 提供管理员手动清理入口。
- 容量统计包含每群、接收账号和模型的切片数量；重复内容不自动删除。

## P0 验收记录

2026-12-21 已完成 P0：

- MySQL 独立备份约 1.22 GiB，核心表及 Flyway 历史恢复验证通过。
- 已知 1 条撤回消息残留向量已清除。
- 后端全量测试 755 项通过、1 项跳过；前端 guard 和生产构建通过。
- `GET /api/kb/vector-health` 实测返回 200，当前失效率、模型不一致和维度不一致均为 0。
- 使用专用无效探针调用 `POST /api/kb/vector-cleanup`，接口删除 1 条且数据库剩余为 0。
- DSH `3080` 在重启后端前后保持同一进程，未被中断。

## P1 当前实现与验收

- V9 已新增 `kb_vector_sync`，消息写入和 Outbox 登记使用同一 MySQL 事务；删除、撤回、归档会覆盖为 DELETE 任务。
- RabbitMQ 投递由后台中继完成，消费者成功后收敛为 `INDEXED`/`DELETED`，技术失败进入 `FAILED` 并按指数退避重试。
- Qdrant `v1.20.4` 使用 Docker 命名卷 `qqai_qdrant_storage` 和 `qqai_qdrant_snapshots` 保存在线数据，避免 Windows bind mount 的文件系统风险。
- 现有向量从 MySQL 直读导入，不重新调用 Embedding；Collection 为 `qqai_messages_v1_512_cosine`，稳定 Alias 为 `qqai_messages_current`。
- 首次命名卷迁移后导入 `187,975` 个点，MySQL/Qdrant 总数、每群、每账号计数完全一致；6 个 Payload 索引均已创建。
- 带 `group_id + self_qq + model_version` 的过滤查询返回自身为 Top-1，跨账号无泄漏；20 次查询 p50 约 14 ms、p95 约 29 ms。
- 快照导出约 594 MiB，SHA-256 校验一致；恢复到独立 Collection 后点数为 `187,975`，临时恢复库已删除。
- 当前查询路径仍使用 MySQL 向量和 RRF，Qdrant 尚处于影子索引阶段；下一步切换到 `VectorStore` 并做影子对比。

## P2 当前实现与验收

- 新增 `KbVectorStore` 抽象、MySQL 实现和 Qdrant REST 实现；`kb.qdrant.mode` 支持 `mysql`、`shadow`、`qdrant`，Qdrant 不可用时自动降级关键词。
- 新消息在生产事务完成后由 Outbox 消费者写入 MySQL，并同步 upsert Qdrant；删除、撤回、归档和批量失效清理会传播到 Qdrant。
- Point ID 使用与导入脚本一致的 UUIDv5；Point Payload 增加 `embedding_id`，可在大批量导入与持续双写并行时按截止 ID 精确对账。
- 30 条真实群消息影子查询中，MySQL 与 Qdrant 向量 Top-1 一致 30/30，Top-20 平均重合 `19.43/20`（约 97.2%）。
- 切换到 Qdrant 后，同一组 30 个固定查询最终 Top-5 平均重合 96.7%，Top-1 一致率 96.7%。
- 同一批 60 次端到端请求对比：MySQL 路径中位 1.92 秒、p95 10.16 秒；Qdrant 路径中位 237 毫秒、p95 1.77 秒。
- 修复长消息在第 512 个 Java UTF-16 位置切断 emoji 代理对、导致 Embedding sidecar 返回 500 的边界问题；失败任务保留在 Outbox 中，修复后可恢复为 `INDEXED` 并补齐 MySQL/Qdrant 两侧切片。
- 后端全量测试 773 项通过、1 项跳过；修复后切片、索引、Qdrant 写入等相关定向测试再次通过。
- 当前部署环境默认使用 Qdrant；仓库默认仍保持关闭/MySQL，需显式配置 `KB_QDRANT_ENABLED=true`、API Key 和 `KB_QDRANT_MODE=qdrant`。回退只需把模式改为 `mysql` 并重启。

## P3 当前实现与验收

- 新增 `KbQdrantOpsService`，默认每 5 分钟比较 MySQL 当前模型切片数与 Qdrant Collection 元数据点数，同时统计 Outbox backlog 和 FAILED 数量；漂移阈值默认 200，超阈值记录告警。
- Prometheus 增加 `qqai.kb.vector.mysql.count`、`qqai.kb.vector.qdrant.count`、`qqai.kb.vector.count.drift`、`qqai.kb.vector.sync.backlog`、`qqai.kb.vector.sync.failed`、`qqai.kb.vector.reconcile.ok`。
- `GET /api/kb/vector-shadow` 增加 `ops` 快照；`POST /api/kb/vector-ops/reconcile` 可由管理员立即对账。
- 新增 `deploy/qdrant/backup-snapshot.ps1`，负责创建快照、5xx 时重启重试、导出到 D 盘、SHA-256 校验、写 manifest，并默认保留最近 7 份。
- 当前 Collection 已创建约 0.63 GiB 快照，导出文件 SHA-256 与 Qdrant 返回值一致；此前同机制快照已完成独立 Collection 恢复演练。
- Qdrant 写入增加 5xx/IO 短重试，失败后仍由持久化 Outbox 退避重试；失败消息 `251996` 已在修复切片 Unicode 边界后恢复为 `INDEXED`。
- P3 完成后端全量测试 776 项通过、1 项跳过；管理员对账接口与 6 个 Prometheus 指标均已实测返回。
- 已注册 Windows 计划任务 `QQAI-Qdrant-Backup`（每日 04:15）和 `QQAI-Qdrant-Stability`（每日 04:45），两者均以当前登录用户运行；计划任务实际触发验证通过，稳定性任务退出码 0，快照任务成功导出约 0.65 GiB 文件。
- 注册只读任务 `QQAI-Qdrant-P4-Readiness`，从最早可退役时间次日的 `2027-01-04 17:10` 起每日检查；它只生成门禁报告，不执行 `ALTER/DROP`。
- 当前 Windows 用户的 Docker Desktop `AutoStart=false`；计划任务会通过 `docker desktop start --timeout 180` 主动启动 daemon，再等待 Qdrant 健康恢复，因此不依赖 Docker Desktop 的登录自启动选项。
- 稳定性证据按日写入 `qdrant-runtime\stability`；新增只读 `p4-readiness.ps1` 门禁，要求至少 14 天连续健康证据、漂移/失败/孤儿为零且快照新鲜。当前切换基线为 `2026-12-21 17:06:31 +08:00`，最早可在 `2027-01-04 17:06:31` 后进入 P4。

## P4 预演记录

2026-12-21 使用 P0 独立备份恢复到临时库完成无损退役演练：

- 演练只修改 `qq_chat_p4_dry_run_*`，执行结束后自动删除临时库。
- 删除 `message_embedding.vector` 前后行数均为 `185483`。
- 切片文本总量删除前后均为 `2221776` 字符。
- `vector` 列确认不存在，`message_id`、`group_id`、`chunk_text`、`content_hash`、`model`、`dim` 六个关键列保留。
- InnoDB 独立表空间从约 `1492 MiB` 降至 `64 MiB`，实际回收约 `1428 MiB`。
- `information_schema.tables` 在重建后可能仍显示旧统计，验收应以 `information_schema.innodb_tablespaces.file_size` 和实际文件大小为准。

该预演证明 P4 SQL 路径可行，但不构成生产退役许可；生产执行仍必须等待 `p4-readiness.ps1` 通过，并在执行前创建新的 MySQL 备份和 Qdrant 快照。

## P4 接手执行计划（2026-12-21）

当前仍处于 14 天稳定期，生产 MySQL `message_embedding.vector` 列保持只读保留。P4 代码只在隔离分支 `p4/retire-mysql-vector` 准备，不合并到 `main`，也不执行任何生产 `ALTER/DROP`。

优先级与验收顺序：

| 优先级 | 工作项 | 验收标准 |
| --- | --- | --- |
| P4-A 代码退役 | 删除实体向量字段；索引写入直接使用内存向量；查询仅走 Qdrant；移除 MySQL/SHADOW 查询路径和旧向量缓存 | 后端编译与全量测试通过；Qdrant 故障时只降级关键词；不再有 `getVector/setVector` 引用 |
| P4-B 重建能力 | 提供从 `message_embedding.chunk_text + messages` 重新调用 Embedding sidecar 并分批重建 Qdrant 的工具 | 不依赖旧 `vector` 列；支持断点、限量和完整对账；脚本单测与语法检查通过 |
| P4-C 迁移演练 | 新增仅删除 `message_embedding.vector` 的 V10；P4 预演脚本直接执行 V10 源文件；不改 V7/V8，不删除真实消息 | 在 P0 独立备份恢复的临时库完成删列和 `OPTIMIZE TABLE`；行数与切片文本不变；关键列保留；临时库自动删除 |
| P4-D 生产门禁 | 等到 `2027-01-04T17:06:31+08:00` 后运行只读 `p4-readiness.ps1`；通过后创建新的 MySQL 备份和 Qdrant 快照 | 门禁无 blocker；新备份可读；快照 SHA-256 与恢复演练通过；此前不得停止后端或执行 V10 |
| P4-E 切换验收 | 受控停止后端，执行 V10 与表空间回收，部署 P4 构建并完成查询、同步、对账和故障降级验收；通过后才合并并推送 `origin/main` | 消息链路正常；Qdrant 数量/群/账号对账一致；Qdrant 故障时关键词可用；DSH `3080` 全程不中断 |

执行边界：

- P4-A 至 P4-C 仅使用隔离 worktree 和临时数据库，完成测试后提交并推送远端 P4 分支。
- P4 分支的准备提交不代表生产退役完成；稳定期门禁未通过前禁止合并到 `main`。
- 不修改 V7/V8，不删除真实消息，不输出数据库口令、JWT 或 Qdrant API Key。
- 生产切换前必须重新核对后端端口 `8081`、DSH 端口 `3080`、Qdrant `6333/6334` 和当前 jar/进程基线。

## P4 准备验收记录（2026-12-21）

P4-A 至 P4-C 已在隔离分支 `p4/retire-mysql-vector` 完成并推送；该分支尚未合并到 `main`。当前最新提交为 `30b6521`，包含向量退役代码、重建工具、切换预检、切换后验收和回滚手册。

- 后端已移除 `MessageEmbedding.vector` 字段、MySQL/SHADOW 查询实现和旧向量缓存；检索只保留 Qdrant 路径，Qdrant 不可用时降级关键词。
- 索引写入改为直接使用本次 Embedding 返回的 `float[]`；不再从 MySQL JSON 列解析向量。
- `import_mysql_vectors.py` 支持在 V10 删列后按 `chunk_text` 调用本地 Embedding sidecar 重建 Qdrant，保留断点、限量、Alias 保护与群/账号对账；Python 单测 5 项通过。
- 后端全量测试 772 项通过、0 失败、0 错误、1 跳过；前端 guard 和生产构建通过；P4 fat jar 构建通过。
- `p4-dry-run.ps1` 已改为直接执行 V10 源文件。临时库演练删除前后均为 `185483` 行，切片文本均为 `2221776` 字符，关键列保留，表空间 `1492 MiB -> 64 MiB`，回收约 `1428 MiB`，临时库无残留。
- 核验时生产 `message_embedding.vector` 仍存在，后端 `8081` 与 Qdrant `6333` 健康；生产列未删除，P4 代码未部署。
- 新增 `p4-cutover-preflight.ps1`，只读核对稳定期门禁、V10、P4 jar、MySQL/Qdrant、Outbox 和 8081；`P4-CUTOVER-RUNBOOK.md` 明确由 P4 jar 启动时通过 Flyway 执行 V10，再执行 `OPTIMIZE TABLE`，避免手工删列造成 Flyway 版本冲突。
- 2026-12-21 蓝屏恢复后，预检发现 3 条 Outbox FAILED，根因均为 Embedding sidecar `8099` 未恢复导致连接拒绝。按原配置启动并预热 sidecar 后，3 条任务自动重试成功，当前 FAILED 为 0，MySQL/Qdrant 均为 `199516`。
- 修正门禁脚本支持隔离 worktree 显式传入主线 `backend/.env`。最新预检除稳定期天数和证据天数外无其他 blocker。
- 新增 `p4-post-cutover-verify.ps1`，只读核对 Flyway V10、关键列、切换前行数/文本基线、Outbox、Qdrant 总数与 Alias、当前模型群/账号对账、表空间和 8081 健康。切换前实测会准确拒绝“基线未就绪、向量列仍存在、V10 未记录”三项预期条件；对账已按当前完整范围 `199516/199516` 通过。
- 切换预检补充 Qdrant Alias、后端健康、Embedding sidecar 预热状态、模型路径和磁盘余量检查。最近实测 Alias 正确、后端 `ok`、Embedding `ok`、D 盘可用 `72.21 GiB`，除稳定期外无 blocker。

当前停在 P4-D 门禁：最早 `2027-01-04T17:06:31+08:00` 后才能运行只读就绪检查；门禁通过前不执行生产 V10、不合并 P4 分支。

到期待办已另存为 [`doc/P4-CUTOVER-REMINDER.md`](../../../../doc/P4-CUTOVER-REMINDER.md)，并在 Codex 当前会话设置 `2027-01-04 17:10 +08:00` 的一次性提醒。

## 安全与回滚

- Qdrant 只监听 `127.0.0.1:6333/6334`；在线数据使用 Docker Linux 命名卷，快照导出到 `D:\ai\Documents\qq-web\qdrant-runtime\snapshots-export`。
- MySQL 旧向量列在查询切换后至少只读保留 14 至 30 天。
- Qdrant Collection 升级通过新 Collection 和 Alias 原子切换，不原地混写不同模型。
- Qdrant 不可用时必须回退 MySQL 关键词检索。
- 旧向量列退役前必须再次创建独立 MySQL 备份，并验证 Qdrant 快照恢复。
