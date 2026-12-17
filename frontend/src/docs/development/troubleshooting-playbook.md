---
title: 排障手册索引
description: 分渠道与分组件定位、四步排查命令、降级行为与已修复回归基线
updated: 2026-12-17
---

## 先确认问题在哪一层

排障从“当前使用哪个渠道、哪个组件、消息卡在哪一步”开始，不先猜端口或反复重启。浏览器端、后端、中间件与外部组件各有独立日志和状态。服务端组件的运行态统一在管理后台“组件控制”或登录后的 `/api/system/components`，公开兼容端点 `/api/system/component-status` 只给登录页状态灯用。旧的一键启停和固定三组件思路不再适用，本系统实际管理 NapCat、SnowLuma、AstrBot、GPT-SoVITS、Embedding 五个组件，官方机器人在后端进程内运行。

以下 PowerShell 准备一个管理员会话，后续业务接口复用；占位密码不要写进脚本文件或提交仓库。首次管理员随机密码在启动目录的 `data/initial-admin-password.txt`，不会出现在日志里。

```powershell
$s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$body = @{ username = 'admin'; password = '<ADMIN_PASSWORD>' } | ConvertTo-Json
Invoke-RestMethod http://127.0.0.1:8081/api/auth/login -Method Post -ContentType 'application/json' -Body $body -WebSession $s
Invoke-RestMethod http://127.0.0.1:8081/api/system/health
Invoke-RestMethod http://127.0.0.1:8081/api/system/im/status -WebSession $s | ConvertTo-Json -Depth 8
Invoke-RestMethod http://127.0.0.1:8081/api/system/components -WebSession $s | ConvertTo-Json -Depth 8
```

`/api/system/health` 返回 `status:"ok"` 且 `napcat` 为 `available` 只说明后端在响应并且网关探测通过，不证明 QQ 已登录、模型可用、数据库或 RabbitMQ 健康。`/api/system/im/status` 的 `provider` 是启动时生效渠道，`configuredProvider` 是后台保存的目标，`restartRequired:true` 表示要重启后端才切换。`capabilities` 的 `true` 是当前渠道已接线且支持，不代表发送配额一定够。详见[架构说明](architecture)。

## 四步定位法

### 1. 查数据库事实

先确认问题数据是否已经入库，不在前端报错上猜后端。通过业务接口、管理页面或只读 SQL 查最近消息、`processed`、`ai_summary_short`、`media_pending`、`group_digest`、`message_embedding` 计数与 `flyway_schema_history`。只做查询，不直接改生产消息、用户或积分字段绕过业务规则。消息表检查时注意数据库自增 `id` 与上游 OneBot `message_id` 不同，接口如回复、摘要用前者，去重与上游引用用后者。

### 2. 查应用日志与审计

固定从 `backend/` 启动后，应用日志在 `backend/logs/application.log`，组件日志在 `backend/logs/components/<id>.log`。日志每行带时间、线程、级别、traceId 与 logger；先按时间窗口和 traceId 查，再用关键词缩小。不要只看控制台最后一行。

```powershell
cd D:\ai\Documents\qq-web\qq-ai-assistant\backend
Get-Content .\logs\application.log -Tail 150
Select-String -Path .\logs\application.log -Pattern 'ERROR|WARN|Rabbit|Redis|降级|摘要|日报|embedding|官方' | Select-Object -Last 60
Get-ChildItem .\logs\components | Select-Object Name,Length,LastWriteTime
```

审计日志记录组件启停、摘要批量启停与配置修改、日报推送、管理员改密/重置、账号管理等动作。管理员通过 `/api/admin/audit-logs` 页面查谁在何时改了什么；审计成功不代表外部平台一定收到，要结合消费者或网关日志。

### 3. 查队列积压与死信

界面异常、媒体占位或摘要迟迟不出现时，确认相关 RabbitMQ 队列的 Ready、Unacked、消费者数与死信。队列仍在增长而消费者为 0 时，检查监听是否启动、服务是否连错 RabbitMQ。六组队列、DLQ 行为与重投步骤见专门文档。

```powershell
docker ps --format "table {{.Names}}\t{{.Ports}}"
docker exec RABBITMQ_CONTAINER rabbitmqctl list_queues name messages messages_ready messages_unacknowledged consumers
```

队列积压处理、手工重投与清空止损见[消息队列指南](rabbitmq-guide)。先用对应业务接口止损，不要直接 Purge 所有队列或移动 DLQ。

### 4. 查组件与外部依赖直连

通过组件视图看 `state`、`running`、`healthy`、`owned`、`pid`、`ports`、`lastError`、`autoStart` 与 `actions`。探活与进程状态只是第一层：OneBot 是否登录、AstrBot 是否有可用模型、GPT-SoVITS 当前加载哪个角色、Embedding 模型是否已加载需要各自接口确认。需要直连时只用本机回环地址与受控凭据，不把测试密钥或完整 Cookie 发到公共渠道。

```powershell
# 只读端口占用与进程；把结果与组件视图的 ports、pid 对照
Get-NetTCPConnection -State Listen -LocalPort 8081,5173,3306,5672,6379,6099,6100,3000,3001,5099,6185,8000,8099 -ErrorAction SilentlyContinue |
  Select-Object LocalAddress,LocalPort,OwningProcess
Get-Process -Name java,node,python,QQ,NapCatWinBootMain -ErrorAction SilentlyContinue | Select-Object Id,ProcessName,Path
```

## 分渠道排查

### 当前是 NapCat 或 SnowLuma

1. 看 `/api/system/im/status` 是否 `provider` 为 `napcat` 或 `snowluma`，若刚切换渠道 `restartRequired:true` 先重启后端。NapCat 与 SnowLuma 不能同时在线抢同一机器人账号。
2. 看组件 `state`。NapCat 探活 `6099`，SnowLuma 探活 `5099`、另占 `3000/3001`。`RUNNING` 仅说明受管进程与探针可达；NapCat 是否扫码登录，用 `GET /api/system/napcat/login-status` 或渠道入口看。`loggedIn:false`、`qq` 为空通常还没扫码或登录掉线：NapCat 普通用户在机器人未登录时可取二维码，已登录后再拉码换号仅管理员可做；接口每分钟 20 次限流，403“需要管理员权限”是防顶号，不是二维码坏了。SnowLuma 登录入口仅管理员可见，本机默认打开 WebUI 进程注入页，按页面先登录 QQ 客户端、加载进 QQ 进程，OneBot `3000` 开始监听；配置了 noVNC 地址才走远程桌面。
3. 机器人在线但网页没新消息：检查 OneBot 上报目标指向 **后端 `http://<backend>:8081`** 的 Webhook 或 `/api/napcat`，不是前端 `5173`。核对 `NAPCAT_TOKEN` 与 OneBot 调用令牌、`NAPCAT_WEBHOOK_TOKEN` 与后端验证配置一致；登录/保存配置后令牌不回显全量，改值要两端同步。SnowLuma 入站签名用 `X-Signature: sha1=HMAC_SHA1(accessToken, body)`，不是只配 Bearer 就能覆盖所有上报。检查 SnowLuma 上报自身消息，避免网页发送后不入库或重复入库。
4. 网页消息正常但不实时弹新消息：看浏览器 `/ws/messages` 握手与订阅，令牌过期、退出后旧 Cookie、用户被禁、`tokenVersion` 变化都会拒绝。检查反向代理是否升级 `/ws/messages`。队列 `broadcast.queue` 空不代表没走广播，Redis 启用时优先走 `qqai:ws:broadcast`；多实例只有启用 Redis 才能把广播送到每个实例。看应用日志 WebSocket、Redis 发布、Rabbit 回退告警。
5. 出站发送失败：看模型返回或 `503` 文案。文本、图片、文件、引用、合并转发、撤回同步、表情回应、戳一戳在 OneBot 渠道有不同接线与大小限制。群媒体用 `POST /api/groups/{groupId}/send-media`，超 `20MB` 或当前渠道能力值会拒绝；网页发送成功与否看响应与审计，不以本地自行插一条消息代替回传。NapCat 可能仍占用旧 QQ 进程，停止超时会显示 `FAILED` 与 `lastError`。

### 当前是 QQ 官方机器人

1. 看 `/api/system/im/status` 的 `officialConfigured`、`officialGatewayReady`、`officialGatewayOnline`，以及 `im/admission` 的入口类型。网关是后端进程内 WebSocket，不在组件列表里，也没有可单独启动的官方组件。用户中心保存机器人配置并激活、管理员启用当前生效机器人、IM 配置页选择 `official`、重启后端，缺一步都会停在未就绪。当前只允许一个生效官方机器人，管理员的“启用”会改变生效配置。
2. 配置齐全但 `officialGatewayOnline:false`：看应用日志中官方网关鉴权、连接、心跳与事件订阅错误，核对 AppID/AppSecret、开放平台凭证有效期、出口 IP 白名单与平台侧事件订阅。不要把 NapCat 的 `NAPCAT_TOKEN` 当官方凭据，也不要从日志复制完整密钥到工单。仅 `officialGatewayReady` 表示本地有配置，不代表平台连接成功。
3. 群里 @ 机器人无响应：官方只接群文本、@、图片、TTS 语音、群图片与文件出站；私聊、撤回同步、合并转发发送、表情回应、戳一戳未接入，前端能力位会隐藏。若群只 @ 机器人收不到全部消息，需要群主开启“接收所有消息”。官方群标识是 `group_openid`，网页侧需官方绑定权限；没有绑定记录也不能在群列表里看到并发送。
4. 能收到群消息但回复被拒：先看是否被动回复窗口过期。网关记录源消息首次接收时刻，默认 60 分钟，重复事件不延长，未知接收时间的源消息直接拒绝；窗口过期不会自动改主动消息。主动消息有本地滑窗（Bot 每分钟 30、单群每分钟 20、单群每上海自然日 1000），超限本地不发 HTTP。被动和主动计数多在进程内，官方返回码是最终依据，重启或换实例不会恢复平台配额。错误提示不够时查网关日志中的官方错误码，不靠循环重试刷接口。
5. 发送到的文件、图片或语音异常：单文件不得超过 5MB，图片走媒体上传后发，文件属于主动发送且不携带引用；同条图文会拆成图片与文字两条，图片成功文字失败时不会把图片撤回。TTS 文本不超过 500 字，先校验绑定、窗口、配额，再合成上传并扣费；失败分支会尝试按本次请求键退还预扣积分，积分仍未回来看审计与退费异常日志。`msg_seq` 同源最多到 5，Redis 不可用时离线序号是进程内计数。官方 TTS、图片文件与频控目前只经过单元测试、HTTP mock 与只读浏览器夹具，未用真实官方群、线上凭据与出口白名单做实机联调，排查时不要把其他渠道行为或 mock 结果当平台保证。

## 分组件排查

| 组件或能力 | 先看什么 | 常见原因与处置 |
| --- | --- | --- |
| AstrBot | 组件 `astrbot` 是否 `RUNNING`；打开对话或管理员模型来源页；查 `astrbot.log` 与应用日志调用模型错误。 | 进程探活可达但模型不可用：令牌、API 地址、模型供应商/档案配置、上游账号余额或限流。模型名在 AstrBot 中不存在会回退档案默认或报错，看实际调用日志；修改配置后按页面提示同步。模型失败会影响 AI 对话、摘要、日报与自动回复，但普通消息入库仍成立。 |
| GPT-SoVITS | 组件 `gpt-sovits`，端口 `8000`，管理员 `/api/system/tts/endpoints`；查对应组件日志。 | 端口可达但语音失败：推理权重或配置错误、角色未加载、超时。后端缓存各推理实例当前角色，手工重启推理进程后缓存可能过期，管理员调用 `POST /api/system/tts/endpoints/reset` 清空端点记忆再试，不要只重启后端。多个角色落到同一实例会看起来仍排队，查看端点分配。语音失败扣费按 TTS 服务退费规则处理。 |
| Embedding（RAG） | 组件 `embedding`，`http://127.0.0.1:8099/health` 的 `status`、`dim`、`error`；管理员知识库状态；查 `embedding.log`。 | `not_loaded` 在首次向量请求前正常，不代表进程故障；模型不放送到公网。首次调用后仍无法加载，多因模型目录缺失、依赖未安装或显存/内存不足，接口返回 503 时 RAG 自动关键词兜底，所以对话可能仍回答但质量下降。见下节。 |
| 组件启动失败 | `GET /api/system/components` 的 `state`、`lastError`、`owned`、`pid`、`ports`；应用日志 `组件` 与组件日志。 | 命令或工作目录无效返回 400，核对 `NAPCAT_HOME`、`SNOWLUMA_HOME`、`ASTRBOT_HOME`、`GPT_SOVITS_*`、`EMBEDDING_HOME`、`EMBEDDING_PYTHON`。端口被陌生程序占用，显式 start 409；`STOPPED` 但端口可达多是陌生进程或禁用渠道，不显示为运行中。已 `RUNNING` 后连续 3 次探活失败会 `DEGRADED`，恢复探活回到 `RUNNING`，编排器不自动重启，需要人工读 `lastError` 后重启。停止超时 10 秒后 `FAILED`，看残留进程与端口。 |
| 登录页状态灯不更新 | 公开 `/api/system/component-status` 返回五项 `running/status`。 | 状态灯仅表达进程运行，不表达 QQ 登录、模型加载或外部平台可发。旧兼容端点状态值是小写 `running`、`stopped`、`failed`、`degraded` 等；新页面组件视图用 `state` 与 `actions`，两者不要混用。 |

不要用 `Get-Process` 按名称一次性杀光 `python`、`node`、`QQ`。先对照组件 `pid`、`ports` 与工作目录，停止本服务拥有的进程；组件控制接口会按描述符清理并写审计。

## Redis、限流与登录态

Redis 默认启用但不是消息与账号持久化的唯一来源。`REDIS_ENABLED=false` 或连接故障时，日志只节流告警，不会把 `/actuator/health` 整体标 DOWN，`management.health.redis.enabled=false` 已关闭其健康指示器。具体看应用日志“Redis 限流失败，回退内存计数”或“回退”，以及指标 `qqai_redis_fallback_total{component=...}`、`qqai_redis_command_seconds`；管理员可查 `/actuator/prometheus` 或管理后台指标。Redis 恢复后客户端自动重连，WebSocket Pub/Sub 订阅每 15 秒重试直到建立，不需要重启后端。

- 限流：登录每 IP+用户名每分钟 5 次，注册每 IP 默认 5 次，找回、单条摘要、群发送等各有键。触发时返回 429，等待窗口即可；Redis 故障回退内存时单机仍限流，多机计数各自独立。不要为了正常误触去长期关闭限流或删除共享键。
- JWT 黑名单：登出写 Caffeine 本地缓存、`token_blacklist` 数据库表与 Redis `qqai:jwt:blacklist:<jti>`，TTL 对齐令牌自身过期。重启后端会从数据库恢复未过期条目，Redis 丢失也能在一小时内重新同步；Redis 故障期间多实例可能短暂不同步。旧浏览器令牌 401 时重新登录，改密/重置后所有旧令牌 401 是预期，不是会话故障。
- Cookie：HTTPS 页面如果仍无法保持登录，核对 `APP_COOKIE_SECURE` 与实际访问协议。设为 `true` 却在纯 HTTP 访问时浏览器不会回传 `Secure` Cookie。开发用 localhost 可保持默认，生产上 HTTPS 后设 `true`。前后端跨主机部署还受 `CORS_ALLOWED_ORIGINS`、`TRUSTED_PROXIES` 与 SameSite 影响，优先同源反向代理。
- 账号被拒：404 或 401 不一定是密码错，账号禁用、改密后旧令牌、退出后重放都返回 401。管理员检查 `active`、`tokenVersion`、最后登录时间。至少保留一位可用管理员，最后一位不能降权、禁用或删除。
- 二维码与找回：匿名请求 `/api/system/napcat/qrcode-image` 或旧 Cookie 失效后请求受保护接口 401 是预期，别把二维码接口加进公开白名单。忘记密码接口对外总显示成功，若收不到信先查 `MAIL_ENABLED`、SMTP 主机端口、账号授权码、`MAIL_FROM` 与发件日志；SMTP 失败不会告诉请求者邮箱是否存在。验证码默认十分钟、最多五次尝试，重发会使旧码失效。

## 摘要、日报与 RAG 的典型症状

**消息有摘要按钮但点后一直无结果或 503**：先确认总开关、消息是否属于可见群、正文是否可渲染；看 AstrBot 模型供应商与摘要模型配置。404 是消息不存在，400 是无文本，429 是每用户每分钟 10 次限额，503 是模型不可用或空返回。已有摘要按钮走缓存不调用模型，要刷新内容用强制重算。模型只返回普通段落时会当纯文本摘要显示，这是解析回退，不是队列失败。

**批量摘要投递成功但进度不动**：`GET /api/messages/process/status` 同时看 `queueDepth`、`processing`、`batchDone`、`totalPending`。若 `queued=0` 是筛选条件无候选，检查 `onlyText=true` 排除了非 TEXT、以 `[` 开头的占位、长度不足、已处理或白名单外消息。若 `queued>0` 但 `doneToday` 不增加，查 `ai.analysis.queue` 消费、AstrBot 连接与 `ai.analysis.dlq`；DLQ 不改消息，修复后重新投递。停止接口清空队列但无法取消正在模型请求中的少量任务，完成后仍可能出现摘要。

**群日报没有或重复生成**：当天无可摘要纯文本（400）不会生成空日报；`enabled=false` 或不在白名单连读取也 403。手动同步与消费者共用同群同日唯一记录，已存在不加 `force=true` 会返回旧内容；修改了模型或消息后需强制重算。异步接口返回 `queued` 不是完成，轮询最新或历史接口；`group.digest.queue` 与 DLQ 查技术失败，业务拒绝（400/403）不进 DLQ。定时未生成时检查 `digestCron` 六段表达式、是否为空、`digestGroups` 是否写成不存在的群、白名单和当天是否已有日报；保存后应见调度器重新注册日志。手动推送仅管理员且只推已有日报，不隐式调用模型；推送失败看当前渠道网关与审计。`estimatedTokens`、`processed` 与摘要格式细节见[AI 摘要实装方案](ai-summary-design)。

**RAG 检索不到、回答没有引用或向量不工作**：先查 `/api/kb/status?groupId=` 的 `enabled`、`eligible`、`pending`、`chunks` 与 `embedding` 组件。`eligible` 有值、`pending` 等于 `eligible` 通常是新消息未消费或 Embedding 未就绪，不是搜索词问题；历史消息需要管理员按群补索引，补索引只投递 `kb.index.queue`，不等待完成。`pending` 不再积压且 `chunks` 增加后，再调用管理员或群成员的 `/api/kb/search?q=测试词&groupId=群号`，看 `mode` 与返回 `messageId`。如果向量服务失败，搜索会自动退化为关键词且通常不报错，需从应用日志“降级关键词”、sidecar `/health` 和 `kb.index.dlq` 确认。`not_loaded` 首次向量请求前是正常的；卡在加载失败看模型目录、`dim=512`、`KB_MODEL_PATH` 与 `KB_EMBEDDING_BASE_URL` 是否都指向同一实例。后台知识库卡片显示“混合召回”只是配置与组件运行态综合提示，不能证明模型加载成功或向量请求没失败；向量服务进程运行而模型未加载时仍可能显示该标签。模型或维度改变要重建全部向量，归档、撤回、删除消息不参与检索。群内问答与网页引用失败该任务不会像队列那样死信恢复，需重试检索。设计边界见[知识库（RAG）接入方案](rag-knowledge-base-design)。

**AstrBot 群聊自动回复不走或用了错误人格**：自动回复有自己的 `ai.reply.*` 运行配置，与 `ai.summary.*` 相互独立，默认关闭。群聊 @、私聊、网页会话的人格触发者不同：单条摘要和日报取请求用户，批量取发起批量管理员，定时日报无用户走默认。配置修改后看是否持久化、是否被环境变量或旧覆盖值影响，不要只重启了前端。

## 媒体、消息与初始化

- 媒体下载失败会经历消费者总尝试 3 次；图片、视频、其他媒体进 DLQ 后写 `[图片已过期]`、`[视频已过期]`、`[媒体已过期]`，语音写 `[语音转码失败]`，同时清 `mediaPending` 并广播更新。看到占位符是最终失败标记，不只是还在下载；先看 `media.download.dlq` 或 `voice.transcode.dlq` 及日志原因，再查本地 `uploads` 路径权限、磁盘空间、上游媒体链接、语音转码依赖。`MediaPendingRecoveryService` 默认开启，每 60 秒补投超过 15 分钟且未超过 6 小时的待下载消息，最多 3 轮每轮 200 条；它不能把已过期的 QQ 媒体链接救活，异常过大时检查配置与积压。数据库能有消息而媒体长时间为路径或占位，就是这一步未完成。
- 文件上传与群聊媒体是两条路径。后台网页上传接口用 MinIO 文件记录，MinIO 未部署或密钥错误会让上传下载缩略图失败；聊天图片、语音、视频本地落盘不依赖 MinIO。反之 MinIO 正常也不能让 QQ 媒体下载绕过本地保存。
- 首次启动找不到管理员密码：先确认从 `backend/` 启动，随机密码文件在 `backend/data/initial-admin-password.txt`，日志只显示路径不打印密码；设置过长度足够的 `ADMIN_INIT_PASSWORD` 时文件不会生成，登录后要改密并删除初始文件。文件被误删且没有其他管理员时需按运维流程恢复账号，不要将明文写入源码或日志。
- 数据库或 RabbitMQ 连不上时后端通常启动失败，不是前端问题。MySQL 看 `DB_URL`、账号密码、库是否存在与网络；RabbitMQ 看 `RABBITMQ_*`、服务是否启动、虚拟主机与账号权限。升级后启动失败查 Flyway 日志与备份，禁止将 `JPA_DDL_AUTO` 改为 `update` 在生产应急。

## 近期修复与当前回归基线

以下条目已经修复或成为现行口径，不应再按旧故障当作当前未解决缺陷。遇到相似症状仍按上面四步收集新证据。

- 登录状态曾可能被二维码文件等间接信号误判。现在 `/api/system/napcat/login-status` 经网关读取 OneBot 登录信息；二维码接口需要登录，换号仅管理员。`loggedIn:false` 先按真实 OneBot 连接核查。
- 消息入库曾自动投摘要导致队列长期积压与额度浪费，现已移除自动投递，改为按需与管理员批量。摘要是正常空着等触发，不是消费者永久坏了；同时 DLQ 只记录，不会自动重新排队。
- 黑名单与限流曾主要依赖单进程内存，现 Redis 共享路径默认启用但保留降级回退；Caffeine 是本地缓存层之一，数据库 `token_blacklist` 用于恢复，不要再把重启后黑名单一定清空当作现状。
- 组件控制已统一五个描述符与 `/api/system/components`，旧 `/api/system/component-status` 与旧三组件启停只保留兼容。官方渠道使用进程内网关，SnowLuma 使用独立组件；诊断优先用统一接口的 `state` 与 `lastError`。
- 媒体下载增加超时待处理补偿与并发可调，RabbitMQ 现有六组队列，包含 `group.digest.queue`、`kb.index.queue` 与各自 DLQ，媒体 prefetch 默认 2 且并发默认 4。旧队列数量或固定 prefetch 记忆不适用于现行配置。
- RAG 已用本地 Embedding sidecar 实装，向量不可用时自动关键词兜底；官方群图片、文件、TTS 与窗口频控已接线并通过本地测试夹具。官方能力未经真实官方群实机验收这一边界仍然成立，排障时需同时看开放平台返回码。

更多操作见[部署与运维](deployment)与[消息队列指南](rabbitmq-guide)；排障无果时汇总时间窗口、渠道 `provider`、组件 `state/lastError`、相关队列 Ready/Unacked/消费者、脱敏后的日志 traceId 与最小复现步骤，不要提交完整 `.env`、Cookie、验证码或用户聊天原文。
