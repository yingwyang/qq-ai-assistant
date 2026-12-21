# RAG 积压盘点与回填操作手册

## 目标

在不删除既有向量、不修改生产向量列结构的前提下，把“符合 `KbChunker` 切片条件但尚无 `message_embedding` 行”的有效文本消息安全补入索引，并保留可审计、可断点续跑的记录。

## 数据链路

1. `POST /api/kb/reindex` 只把尚未索引的消息主键投入 `kb.index.queue`。
2. `KbIndexConsumer` 调用 `KbIndexService.indexMessage()`。
3. `KbChunker.clean()` 去掉 CQ 码、过期媒体占位符和多余空白；纯图片路径、纯上传路径、纯 HTTP URL 不索引。
4. 文本切片调用本地 embedding sidecar，写入 `message_embedding`。
5. Outbox 再把向量同步到 Qdrant。

幂等依据是 `(message_id, chunk_index)` 唯一约束和 `content_hash`；重复执行不会重复写入相同切片。

## Pending 口径

健康检查、补索引查询和回填盘点必须与 `KbChunker.clean()` 一致：

- 消息类型为 `TEXT/AT/REPLY/APP`。
- 未删除、未撤回、未归档。
- 去掉 `[CQ:...]` 和 `[图片已过期]/[视频已过期]/[媒体已过期]/[语音转码失败]` 后，压缩空白，长度至少 2。
- 清理后若是纯图片路径、纯 `/uploads/` 路径或纯 HTTP(S) URL，则不算 pending。

2026-12-22 修复了旧口径只检查原始 `content NOT LIKE 'http%'` 的问题。旧逻辑会：

- 把 `[CQ:at][CQ:reply]https://...` 这类最终不可索引的纯链接永久算作 pending；
- 把 `https://... 附带说明文字` 这类实际可索引消息错误排除。

## 只读盘点

```powershell
pwsh backend/scripts/rag-pending-inventory.ps1 `
  -GroupsFile bench/rag/runs/pending-groups.txt
```

报告：

```text
backups/logs/rag-pending-latest.json
backups/logs/rag-pending-<yyyyMMdd-HHmmss>.json
```

报告包含总量、时间范围、消息类型、账号、月份、Top 群、embedding 模型/维度、Outbox 状态，以及旧导入 checkpoint 前后的 pending 数。`-GroupsFile` 生成可直接供回填工具使用的群号列表。

阈值审计：

```powershell
pwsh backend/scripts/rag-pending-inventory.ps1 -FailOnPending -MaxPending 5000
```

超过阈值时退出码为 `2`。若配置了 `OPS_ALERT_WEBHOOK`，同时发送失败告警。

## 回填工具

入口：`bench/rag/backfill_kb.py`；实现：`bench/rag/kb_backfill.py`。仅使用 Python 标准库。

鉴权优先读取环境变量，避免把 JWT 放进命令行参数：

```powershell
$env:QQAI_TOKEN = '<ADMIN_JWT>'
```

先 dry-run：

```powershell
python bench/rag/backfill_kb.py `
  --groups-file bench/rag/runs/pending-groups.txt `
  --dry-run `
  --report-file bench/rag/runs/kb-backfill-dry-run.json
```

小批量验证：

```powershell
python bench/rag/backfill_kb.py `
  --groups <groupId> --batch 1 --interval 1 --stable-seconds 5 `
  --checkpoint-file bench/rag/runs/kb-backfill-small-checkpoint.json `
  --report-file bench/rag/runs/kb-backfill-small-report.json
```

完整回填：

```powershell
python bench/rag/backfill_kb.py `
  --groups-file bench/rag/runs/pending-groups.txt `
  --batch 500 --interval 2 --stable-seconds 10 --no-progress-timeout 30 `
  --wait-timeout 900 --max-batches 100 --max-runtime-minutes 45 `
  --checkpoint-file bench/rag/runs/kb-backfill-checkpoint.json `
  --report-file bench/rag/runs/kb-backfill-production.json
```

行为：

- 每批最多 `--batch` 条，默认等待 pending 实际下降。
- 每处理一批原子写一次 checkpoint，进程中断后去掉 `--fresh` 即可续跑。
- HTTP 429/5xx 和网络错误按指数退避重试，写入接口本身幂等。
- 若批后 `--no-progress-timeout` 秒内 pending 未下降，标记该群为 `residual` 并继续其它群；旧 API 口径下的不可索引残留不会拖死整轮任务。
- JWT、聊天原文和 embedding 响应不写入 checkpoint/report。
- `bench/rag/runs/` 已被 gitignore，checkpoint 和报告不会提交群聊数据。

## 验证

每批后检查：

```powershell
pwsh backend/scripts/rag-pending-inventory.ps1
pwsh backend/scripts/healthcheck.ps1
```

另需确认：

- `kb.index.queue` ready+unacked 回到 0。
- `kb.index.dlq` 为 0。
- `GET /api/kb/vector-health` 的 `stale/modelMismatch/dimMismatch` 为 0。
- `message_embedding.model=BAAI/bge-small-zh-v1.5`、`dim=512`。
- Qdrant 点数与补入的 chunk 数一致。

## 2026-12-22 P0 发现

- 旧 healthcheck 口径 pending：`11008`。
- 时间范围：`2026-12-06 21:41:05` 至 `2026-12-21 14:44:26`。
- 分布：`42` 个群、`2` 个账号；`TEXT=9245`、`REPLY=1763`。
- 其中 `10889` 条位于旧 Qdrant 导入 checkpoint `message_id<=190813` 以内，`119` 条位于 checkpoint 之后。
- 既有向量：`199516` 个 chunk / `199320` 条消息，全部为 `bge-small-zh-v1.5` / `512` 维。
- `kb_vector_sync` 仅有 `INDEXED/UPSERT` 和 `DELETED/DELETE`，无 FAILED，说明不是当前 Outbox 故障。
- 结论：主要是历史导入前已缺失的存量索引，不是当前消费者停机。

## 2026-12-22 回填记录

- dry-run：42 个群全部可读，pending 未变化，写入队列 0。
- 单条生产验证：群 `816062658` `1 -> 0`，MySQL 新增 1 个 512 维 chunk，Outbox `INDEXED`，Qdrant `199516 -> 199517`；重复执行 queued=0。
- 首轮受控回填：旧 API pending `8169 -> 26`，queued `8214`，indexed gain `8143`，errors `0`，23 个群完成，8 个群保留旧口径 residual。
- 修正口径后真实剩余：`8` 条，集中在 3 个群；内容均为“HTTP URL + 说明文字”，旧查询会错误排除。
- 部署查询修复后的 JAR 并重启 8081/8099 后，最后 3 个群 `8 -> 0`，queued=8，indexed gain=8，errors=0。
- 最终盘点：`rag.pending=0`，涉及群 `0`、账号 `0`。
- 最终一致性：MySQL `210510` chunk / `210309` 条消息；Qdrant `210510` 点；`(message_id,chunk_index)` 重复 `0`；model/dim 偏差 `0`；vector-health `stale=0`。
- `healthcheck.ps1` 最终 7 项全 OK、0 WARN、0 FAIL，退出码 0；`kb.index.queue=0`、`kb.index.dlq=0`。
- 完整后端测试：`781` 项，0 失败、0 错误、1 跳过，`BUILD SUCCESS`。
- `qqai-rag-backlog-audit` 已实际触发，`LastTaskResult=0`，下次运行 `2026-12-27 07:00`。
- 失败告警已用本地 mock 接收端验证：阈值强制失败时退出码 2，收到 `application/json` 的 `rag-backlog-audit` POST。

## 发布与回退

- 发布前保留旧 fat jar：`backend/target/qq-ai-assistant-1.0-SNAPSHOT.pre-embedding-boot.jar`；若需回到本次修改前的源码状态，可从 commit `fe11d86` 重新打包。
- 重启只针对 8081 后端及其 8099 embedding 子进程；重启前后核对 DSH 3080 进程仍存活。
- 回退代码不会删除本次已写入的有效向量；若需要撤销某次具体回填，按 `message_id` 精确删除并走正常 Outbox，不做全表清理。

## 计划任务

`qqai-rag-backlog-audit` 每周日 07:00 运行只读盘点，默认阈值 5000，超限退出码 2 并发送 `OPS_ALERT_WEBHOOK`。
