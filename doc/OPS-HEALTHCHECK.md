# 运维健康检查与告警

> 脚本：`backend/scripts/healthcheck.ps1`。覆盖后端、RabbitMQ 队列、RAG 待索引、embedding sidecar、磁盘五项。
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
| `rag.pending` | MySQL 直接查询（与 `/api/kb/status` 同口径） | ≤ 5000 | 历史消息回填没跟上 |
| `embedding.sidecar` | `GET :8099/health` | `status=ok` | 默认只 WARN（降级关键词）；`-RequireSidecar` 时 FAIL |
| `disk` | 仓库所在盘剩余空间 | ≥ 5 GB | 磁盘将满，媒体/备份会写失败 |

`rag.pending` 的 SQL 与 `MessageRepository.countKbPending` 一致：排除删除/撤回/归档/媒体，且去掉 `[CQ:...]` 后长度 ≥ 2。

## 3. 定时执行

```powershell
$action = New-ScheduledTaskAction -Execute 'pwsh.exe' `
  -Argument '-NoProfile -File "D:\ai\Documents\qq-web\qq-ai-assistant\backend\scripts\healthcheck.ps1"'
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).Date.AddMinutes(5) `
  -RepetitionInterval (New-TimeSpan -Minutes 10)
Register-ScheduledTask -TaskName 'qqai-healthcheck' -Action $action -Trigger $trigger -RunLevel Highest
```

任务计划里可直接根据退出码判断失败；如需通知，加 `-WebhookUrl`。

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

## 7. 待补

- 接入 Prometheus Alertmanager（`/actuator/prometheus` 已有指标）替代脚本轮询
- 把健康检查结果写入时序库，做趋势与抖动判断
- 队列积压按“持续 N 分钟”判定，而不是单次快照
