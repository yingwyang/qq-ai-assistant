---
title: 消息队列指南
description: 六组交换机与队列全表、重试与死信语义、手工重投与积压止损
updated: 2026-12-17
---

## 拓扑与运行前提

RabbitMQ 承担后端六类异步工作：媒体下载、语音转码、AI 单条摘要、WebSocket 广播、群日报和知识库索引。默认配置是 `RABBITMQ_HOST=localhost`、端口 `5672`、用户 `guest`、密码 `guest`、虚拟主机 `/`。Docker Compose 的 RabbitMQ 镜像带管理插件，端口映射为 `15672` 管理界面与 `5672` AMQP。

`RabbitMQConfig.rabbitMqDeclarationRunner` 是启动运行器，会在应用启动时主动建立连接并声明交换机、队列、绑定。RabbitMQ 未启动、凭据错误或虚拟主机不可用时，后端启动失败，不会静默降级。`app.rabbit.listeners-auto-startup` 默认 `true`，表示监听容器随应用启动；测试设为 `false` 可只测生产端，不自本机抢占业务队列。如果只停用了监听器，任务仍会堆在队列中，不代表消费者正常。

所有业务队列与死信队列都是 durable，交换机为 durable Direct，广播交换机为 durable Fanout。消息统一经 `Jackson2JsonMessageConverter` 序列化，`RabbitTemplate` 与监听工厂使用同一转换器；业务对象字段以 `com.qqai.dto` 下的类为准，修改类名或字段结构时要同时考虑旧消息能否反序列化。

## 交换机与队列全表

| 交换机 | 类型 | 队列 | 路由键 | 死信队列与路由 | 消费者工厂与 prefetch | 用途 |
| --- | --- | --- | --- | --- | --- | --- |
| `qqai.media` | Direct | `media.download.queue` | `media.download` | `media.download.dlq` / `media.download.dlq` | `mediaContainerFactory`，2；并发默认 4 | 下载 QQ 图片、视频、文件等媒体到本地 |
| `qqai.voice` | Direct | `voice.transcode.queue` | `voice.transcode` | `voice.transcode.dlq` / `voice.transcode.dlq` | `voiceContainerFactory`，2 | 语音下载与转 MP3 |
| `qqai.ai` | Direct | `ai.analysis.queue` | `ai.analysis` | `ai.analysis.dlq` / `ai.analysis.dlq` | `aiContainerFactory`，3 | 单条 AI 摘要批量任务 |
| `qqai.broadcast` | Fanout | `broadcast.queue` | 无，Fanout 忽略路由键 | 无死信配置 | 复用 `aiContainerFactory`，3 | 新消息、媒体更新、摘要更新的 WebSocket 广播兜底 |
| `qqai.digest` | Direct | `group.digest.queue` | `group.digest` | `group.digest.queue.dlq` / `group.digest.dlq` | `digestContainerFactory`，1 | 异步与定时群日报，串行避免多份大模型调用并发 |
| `qqai.kb` | Direct | `kb.index.queue` | `kb.index` | `kb.index.dlq` / `kb.index.dlq` | `kbContainerFactory`，4 | 新消息与按群补索引的向量生成 |

每个死信队列绑定在自己的业务 Direct 交换机上，不另建死信交换机。业务队列通过 `x-dead-letter-exchange` 指回本组交换机，`x-dead-letter-routing-key` 指向同组 DLQ 路由。媒体、语音、AI、日报、索引主队列与对应 DLQ 各有一个监听方法，广播只有一个监听。不存在官方渠道专用队列、归档队列或第七组交换机。

媒体队列的 prefetch 由 `app.rabbit.media-prefetch` 配置，默认 2，代码收敛到 1 至 20；媒体消费者并发由 `app.rabbit.media-concurrency` 配置，默认 4，收敛到 1 至 16，最小与最大并发都设为该值。因此默认在途上限约 8 条，不是单个消费者固定写死 5。其他队列的 prefetch 是代码中的常量：语音 2、AI 3、日报 1、索引 4。调整并发前先看下游是网络下载、CPU 转码、外部大模型还是本地向量服务，不要只按 CPU 核数放大。

## 重试与死信语义

自定义监听工厂为每个队列设置独立 `RetryTemplate` 与拦截器，不用 `application.yml` 中另一份通用重试配置替代。技术失败由监听方法抛出异常，`SimpleRetryPolicy` 总尝试次数为 3，退避起点 1 秒、倍率 2、约 1 秒、2 秒、4 秒，单次间隔上限 10 秒。重试耗尽由 `RejectAndDontRequeueRecoverer` 拒绝且不重回原队列，消息按队列参数路由到 DLQ。业务性失败若直接正常返回，就立即确认，不进重试与死信。

| 队列 | 成功结果 | 技术失败与 DLQ 行为 | 业务跳过或特殊边界 |
| --- | --- | --- | --- |
| `media.download.queue` | 把消息 `content` 回填为本地媒体地址，清 `mediaPending=false`，回填时长，推送消息更新。 | 抛异常重试，耗尽后进 `media.download.dlq`。DLQ 监听把原消息 `content` 改为失败占位，清待下载标记并广播更新，不再次抛异常。 | 图片、视频、其他媒体分别写 `[图片已过期]`、`[视频已过期]`、`[媒体已过期]`；消息已不存在只记日志。 |
| `voice.transcode.queue` | 回填转码后本地 MP3 地址，清 `mediaPending=false`，回填时长并推送更新。 | 重试耗尽进 `voice.transcode.dlq`，DLQ 写 `[语音转码失败]`，清待处理标记并广播。 | 处理成功后的占位文本不再重试；需要人工重下时先准备新的媒体任务并避免覆盖有效音频。 |
| `ai.analysis.queue` | 回填 `aiSummary` 结构化字段，`processed=true`，广播消息更新。 | 模型不可用、返回空等抛异常，重试耗尽进 `ai.analysis.dlq`。DLQ 只记错误日志，不改消息。 | 消息不存在或已处理直接确认；空内容标记处理为空摘要。DLQ 中消息的 `processed` 仍为 `false`，人工重跑按当前批量筛选规则再次选中即可。 |
| `broadcast.queue` | 将 `jsonPayload` 直接投递给本机 WebSocket 会话。 | 不设重试与死信，捕获异常只告警，属尽力而为。 | Redis 启用时 WebSocket 广播优先走 Redis Pub/Sub；Redis 不可用或发布失败才回退本队列，因此本队列空不代表前端没收到广播。 |
| `group.digest.queue` | 生成或复用日报并写入 `group_digest`，`force=true` 就地覆盖同群同日记录。 | 技术失败抛异常重试，耗尽进 `group.digest.queue.dlq`；DLQ 只记日志，当天可手动重新生成。 | 总开关关闭、群不在白名单、当天无可摘要消息等 `BizException` 只记日志并确认，不重试。`date` 缺失或非法按今天处理。 |
| `kb.index.queue` | 对消息切片、调用 Embedding、写 `message_embedding`，hash 相同则跳过。 | 向量服务不可用、返回数量或维度不符、数据库异常等抛出并重试，耗尽进 `kb.index.dlq`，DLQ 只记失败日志。 | 非法载荷、已删除、已撤回、已归档、非可索引类型或纯占位内容等业务跳过，主队列直接确认。消息内容 hash 未变也不重算。 |

DLQ 消费者不抛异常，是为了避免死信再次被拒绝后丢失。广播 Fanout 只有一个共享队列，多实例部署时一条广播只会被其中一个实例消费；要跨实例推送给每台实例的浏览器，需启用 Redis Pub/Sub 路径。Redis 降级时多个实例的浏览器推送不保证全部到达。

### 媒体待下载补偿

除队列自身重试外，`MediaPendingRecoveryService` 会定时扫描长时间停在待下载状态的媒体消息并重新投递。默认启用，首次延迟 30 秒，之后每 60 秒运行；只选等待超过 900 秒且未超过 6 小时的消息，每批 200 条、最多补 3 轮。相关参数在 `app.rabbit.media-recovery-*`，测试或排查时可用环境变量关闭。它补的是投递丢失、实例重启等造成的滞留学生，不替代 RabbitMQ 本身，也不保证上游 QQ 媒体链接已过期时仍能下载。

## 生产者与载荷

`MessageQueueService` 是业务侧入口，`send` 发 Direct，`sendToFanout` 发广播，语义化方法包括发送媒体、语音、AI 分析、群日报、广播和知识库索引。AI 分析载荷 `AiAnalysisPayload` 含数据库 `messageId`、`content` 与触发者 `requestedBy`；消费者以数据库消息为准，`requestedBy` 用于选触发者人格，定时任务为空走默认。媒体与语音使用 `MediaTaskPayload`，重要字段有 `messageId`、`rawMessage`、`url`、`groupId`、`mediaType`、`extension`、`fileId` 与 `trustedSource`。广播 `BroadcastPayload` 含 `groupId` 与已预序列化成字符串的 `jsonPayload`，不是嵌套对象。

手工构造 JSON 时使用以下最小示例，字段类型要与类一致：

```json
{"messageId": 123, "content": "待摘要原文", "requestedBy": 1}
```

```json
{"messageId": 123}
```

```json
{"groupId": "123456789", "date": "2026-12-17", "force": false, "requestedBy": null}
```

第一段用于 `qqai.ai` 的 `ai.analysis`，第二段用于 `qqai.kb` 的 `kb.index`，第三段用于 `qqai.digest` 的 `group.digest`。`KbIndexPayload` 只带消息主键，消费时查最新状态，所以投一个已被删除或已归档的 ID 只会被跳过。`AiAnalysisPayload` 的 `content` 仍保留在 DTO 中，但当前消费者主要渲染数据库消息并可能送图，重投旧载荷时以数据库里的当前内容为准。媒体任务还涉及租户来源、文件类型与签名下载，不建议照普通摘要的方式手工拼 HTTP 链接来补下载。

在 RabbitMQ 管理界面手动发布时，把 `content_type` 设为 `application/json`，确认交换机、路由键和载荷符合上表。生产代码的模板还会附带类型信息头，手工重投若遇到转换失败，先查消费者日志中的类型映射错误，必要时改用应用内重投或原消息头部一起保留，而不是反复往同一队列灌消息。最稳妥的重投方式是从 DLQ 做 Move 或把原消息重新发布到对应交换机与业务路由键。

## 查看与止损

先确认管理界面端口与容器名。用 Docker Compose 起 RabbitMQ 时管理地址通常是 `http://localhost:15672`，默认管理员由 compose 中 `RABBITMQ_DEFAULT_USER` 与 `RABBITMQ_DEFAULT_PASS` 决定，可从 compose 使用的环境文件查看，不要把本机开发账号带到生产。

```powershell
# 列出队列、待消费数、未确认数和消费者数
docker ps --format "table {{.Names}}\t{{.Ports}}"
docker exec RABBITMQ_CONTAINER rabbitmqctl list_queues name messages messages_ready messages_unacknowledged consumers

# 查看单队列积压，持续增长且 unacknowledged 少，多为消费者没启动或投递过快
docker exec RABBITMQ_CONTAINER rabbitmqctl list_queues name messages_ready messages_unacknowledged consumers
```

Windows 直接安装 RabbitMQ 时用本机 `rabbitmqctl.bat` 执行同样的子命令。管理界面的 Queues 页面可查看各队列 Ready、Unacked、Total 与消费者数，并可对单条消息 Get messages 查看 JSON。Get 会取走消息，除非明确重投，否则不要把它当作无损预览。

止损顺序：

1. 确认是哪一个队列积压。媒体积压先看 QQ 媒体链接、本地磁盘与并发；AI 积压看 AstrBot 模型响应时间与额度；日报积压看当天群数量与模型；索引积压看 Embedding 端点与磁盘；广播积压先判断 Redis 路径是否失败回退。
2. 降低生产速度或停止产生任务的功能。AI 批量作业可通过管理员接口 `POST /api/messages/process/stop` 清空 `ai.analysis.queue`，保留 DLQ，并返回丢弃条数。日报没有同类清空接口，需要先去掉定时 cron 或改白名单，再人工处理队列。知识库可通过配置关闭自动索引，但已投递任务仍看消费者跳过。
3. 需要清空某个业务队列时，先备份管理界面 Get 的样本或导出队列，再使用管理界面 Purge 或 `rabbitmqctl purge_queue QUEUE_NAME`。只清业务队列，不要顺手清 DLQ。清空后消息不会自动恢复，已清任务要按业务接口重新投递。
4. 停掉故障消费者或保持监听过载时不要直接 Move DLQ 回主队列，否则每次失败都重新经历总 3 次尝试并再次回到 DLQ。先修复模型、向量服务、文件权限或媒体来源，再移动消息；修复后 DLQ 里已占位为失败的本地消息不会因为重投一条索引或摘要任务自动恢复原媒体，需要按对应业务重试。
5. 处理完用 `GET /api/messages/process/status`、管理员组件页与 `GET /api/kb/status?groupId=` 对照积压、待处理与向量数。业务是否恢复以新任务成功和数据库字段变化为准，不以队列瞬间为 0 为准。

常见故障与定位：

- 后端起不来，日志停在 RabbitMQ 首次连接或 `AmqpConnectException`：先查 `RABBITMQ_HOST`、端口、账号、密码、虚拟主机，确认服务允许该连接；默认配置要求 RabbitMQ 必须在线。
- 启动成功但队列一直 Ready 增长：确认 `app.rabbit.listeners-auto-startup` 没被设为 `false`，再看消费者是否有缺少 bean 或反序列化报错。测试配置不应带到运行环境。
- 同一媒体任务被重复下载：先确认没有手工同时多次投递，再查多个后端实例是否共用同一队列、消息是否超时未确认被重新投递，以及媒体补偿扫描是否产生重叠。消费者与补偿都按消息状态与幂等假设设计，排查时不要随意多次 Purge 掩盖根因。
- 摘要进 DLQ：DLQ 只保存原载荷且不改消息，修复 AstrBot 后重新从后台发起批量任务；不要去改历史 `processed=true` 的消息以为会被重新选中。
- 日报 DLQ 增多：通常是大模型超时、响应解析后抛出的技术异常或连续多个群串行太慢。单靠增加日报 prefetch 会让多份大模型请求同时竞争，先确认模型延迟与目标群数量。
- 知识库 DLQ 增多而聊天仍能用：Embedding 不可用会自动退化关键词，因此业务表面正常仍可能在 DLQ 积压。检查 8099 的 `/health`、`status` 是否从 `not_loaded` 变 `ok`、向量维度与 `KB_EMBEDDING_DIM` 是否匹配，再补索引。

排障入口与队列之外的依赖定位见[排障手册索引](troubleshooting-playbook)，组件与端口见[架构说明](architecture)。
