# 运维健康检查与告警

> 脚本：`backend/scripts/healthcheck.ps1`。覆盖后端、RabbitMQ 队列、RAG 待索引、embedding sidecar、Redis、磁盘六项。
> 退出码：`0` 全部通过（允许 WARN）；`1` 存在 FAIL，可直接给任务计划/监控系统判失败。

## 1. 运行

```powershell
# 默认阈值
pwsh backend/scripts/healthcheck.ps1

# 自定义阈值
pwsh backend/scripts/healthcheck.ps1 -MaxQueue 200 -MaxKbPending 1000 -MinDiskFreeGb 10

# sidecar 也要求必须在线（默认只 WARN，因为挂了会自动降级为关键词检索）
pwsh backend/scripts/healthcheck.ps1 -RequireSidecar
```

输出示例（全部正常）：

```
[healthcheck] 2026-12-15 11:11:45  OK=6 WARN=0 FAIL=0
  [OK  ] backend            HTTP 200 (http://127.0.0.1:8081)
  [OK  ] kb.index.queue     ready+unacked=0（阈值 500）
  [OK  ] kb.index.dlq       messages=0
  [OK  ] rag.pending        pending=327（阈值 5000）
  [OK  ] embedding.sidecar  dim=512
  [OK  ] disk               剩余 78 GB（阈值 5 GB）
```

## 2. 检查项与阈值

| 检查 | 数据来源 | 默认阈值 | FAIL 含义 |
|---|---|---|---|
| `backend` | `GET /api/system/health` | HTTP 200 | 后端没起来或健康检查失败 |
| `kb.index.queue` | RabbitMQ 管理接口 `/api/queues/%2F` | ready+unacked ≤ 500 | 索引消费跟不上，队列积压 |
| `kb.index.dlq` | 同上 | messages = 0 | 有索引任务反复失败进了死信 |
| `rag.pending` | MySQL 直接查询（与 `KbChunker.clean()` / `/api/kb/status` 同口径） | ≤ 5000 | 历史消息回填没跟上 |
| `embedding.sidecar` | `GET :8099/health` | `status=ok` | 默认只 WARN（降级关键词）；`-RequireSidecar` 时 FAIL |
| `redis` | `redis-cli -h 127.0.0.1 -p 6379 ping`（可用 `-RedisHost/-RedisPort/-RedisCli` 覆盖；口令读 `.env` 的 `REDIS_PASSWORD`） | 返回 PONG | 不可达记 WARN（限流/黑名单自动回退内存，不让整体 FAIL） |
| `disk` | 仓库所在盘剩余空间 | ≥ 5 GB | 磁盘将满，媒体/备份会写失败 |

`redis` 已实测（2026-12-15）：后端在线时，Redis 在线输出 `[OK] redis 127.0.0.1:6379 PONG`（OK=6 WARN=1 FAIL=0，WARN 为 sidecar 未启动），停掉 Redis 后输出 `[WARN] redis 不可达（应用回退内存）`（OK=5 WARN=2 FAIL=0），两次退出码均为 0。

`rag.pending` 的 SQL 与 `MessageRepository.countKbPending` 一致：先去掉 `[CQ:...]`、过期媒体占位符并压缩空白；清理后长度 ≥ 2，且不是纯图片路径、纯 `/uploads/` 路径或纯 HTTP(S) URL。详细盘点与回填流程见 [RAG-BACKLOG-OPERATIONS.md](RAG-BACKLOG-OPERATIONS.md)。

## 3. 定时执行（已注册）

`backend/scripts/install-scheduled-tasks.ps1` 已注册 `qqai-healthcheck`：每 10 分钟运行 `run-healthcheck.ps1`，把输出追加到 `backups/logs/health-<yyyyMMdd>.log`（保留 14 天），退出码与 `healthcheck.ps1` 一致。

`qqai-rag-backlog-audit` 每周日 07:00 运行只读分布盘点；pending 超过 5000 时退出码 2，并在配置 `OPS_ALERT_WEBHOOK` 时发送告警。

```powershell
# 重建/更新全部计划任务（幂等）
pwsh backend/scripts/install-scheduled-tasks.ps1

# 手工触发一次并查看结果
Start-ScheduledTask -TaskName 'qqai-healthcheck'
Get-ScheduledTaskInfo -TaskName 'qqai-healthcheck'   # LastTaskResult = 0
Get-Content backups\logs\health-20261215.log -Tail 10
```

已实测：任务 `LastTaskResult=0`，日志内 6 项全部 OK。任务以当前用户交互式登录身份运行；用户注销/未登录时不会执行。

> 无窗口启动：安装脚本统一注册 `wscript.exe //nologo //B qqai-launcher\run-hidden.vbs "pwsh.exe" ...`（任务设置 `Hidden=True`），而不是直接执行 `pwsh.exe`——后者在 Interactive 计划任务下每 10 分钟会闪一次控制台窗口（2026-12-16 修复并实测 `LastTaskResult=0`）。`qqai-watchdog` 早已使用同一包装，默认仍为禁用状态。

需要即时通知时：在 `backend/.env` 设置 `OPS_ALERT_WEBHOOK=<url>`（示例见 `.env.example`），`run-healthcheck.ps1` 在退出码非 0 时会 POST `{"text": "...输出末尾..."}`；也可调用时加 `-WebhookUrl` 覆盖。已实测（本地 mock 接收端）：后端停机时退出码 1 且收到含 `FAIL backend` 的告警，恢复后退出码 0 不发送。未配置时只写日志。

## 4. 告警 webhook

```powershell
pwsh backend/scripts/healthcheck.ps1 -WebhookUrl 'https://open.feishu.cn/open-apis/bot/v2/hook/xxx'
```

请求体为通用格式：

```json
{ "text": "[qqai healthcheck] FAIL=1 WARN=0\nFAIL backend: 不可达..." }
```

- 飞书/自建机器人若要求不同字段，改脚本最后一段 `$body` 即可。
- webhook 发送失败只打印警告，不改变退出码。

## 5. 常见判读

| 现象 | 可能原因 | 处置 |
|---|---|---|
| `backend` FAIL，但端口在听 | 启动失败/DB 或 MQ 探测失败 | 看 `backend/logs/` 最新日志，`/actuator/health` 详情 |
| `kb.index.queue` 持续增长 | embedding sidecar 挂了/变慢，或消费者重启 | 先看 sidecar `/health`，再看 `kb.index.dlq` |
| `kb.index.dlq` > 0 | 单条消息索引反复失败 | 查日志中 `KbIndex` 异常，修数据后重投 |
| `rag.pending` 缓慢增长 | 新消息速度 > 索引速度 | 正常可接受；持续增长需扩消费并发 |
| `disk` FAIL | 备份/媒体/日志占满 | 清理旧备份（`-Keep`）、归档日志 |

## 6. 已验证

- 服务全停：`backend` FAIL、`embedding.sidecar` WARN，退出码 1。
- 服务全起：6 项全 OK，退出码 0。
- `-MaxKbPending 10`（实际 pending 327）：`rag.pending` FAIL，退出码 1。
- 2026-12-22 RAG 积压清零后复验：backend、queue、DLQ、pending、sidecar、Redis、disk **7 项全 OK**，`rag.pending=0`，退出码 0。

## 7. 待补

- 接入 Prometheus Alertmanager（`/actuator/prometheus` 已有指标）替代脚本轮询
- 把健康检查结果写入时序库，做趋势与抖动判断
- 队列积压按“持续 N 分钟”判定，而不是单次快照
