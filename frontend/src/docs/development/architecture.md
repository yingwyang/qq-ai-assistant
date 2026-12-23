---
title: 架构说明
description: 拓扑、三渠道接入、组件编排、异步链路、鉴权与设计边界
updated: 2026-12-17
---

## 系统形态

QQ AI Assistant 由三部分组成：`frontend/` 的 Vue 3 单页应用、`backend/` 的 Spring Boot 服务，以及按功能启用的外部组件。

- 后端基于 Spring Boot 3.2.0，开发与构建使用 JDK 21，`backend/pom.xml` 的 `<java.version>17</java.version>` 决定编译目标为 17。开发环境要求 Maven 3.8+。
- 前端使用 Vue 3.5、Vue Router 4、Vite 8 与 ECharts 6。开发时由 Vite 代理 `/api`、`/images`、`/uploads` 到 `8081`，并代理 `/ws` 的 WebSocket 升级。
- 业务数据存于 MySQL 8 的 `qq_chat` 库。Spring Data JPA 的 `ddl-auto` 默认是 `none`，表结构由 Flyway 管理，当前迁移到 `V4__password_reset_codes.sql`。
- RabbitMQ 是启动依赖。应用启动时主动建立连接并声明交换机、队列与绑定，连接不上会启动失败。
- Redis 是可选共享层，默认启用，连接失败时限流、登出黑名单、官方回复序号与 WebSocket 广播回退到进程内或 RabbitMQ 路径。`REDIS_ENABLED=false` 可以整体关闭 Redis 分支。
- MinIO 客户端只用于 `/api/messages/upload` 等文件记录的上传、下载与缩略图。QQ 群图片、语音、视频、文件下载走本地 `backend/uploads/` 目录。启动校验仍要求 `MINIO_ACCESS_KEY` 与 `MINIO_SECRET_KEY` 非空，不用 MinIO 时填占位值即可通过校验，但调用上传接口会失败。

## 总体拓扑

```text
浏览器
  ├─ Vite 5173（开发）或反向代理（生产）
  │    ├─ /api、/images、/uploads ──> Spring Boot 8081
  │    └─ /ws/messages（WebSocket）──> Spring Boot 8081
  └─ 管理后台组件控制

QQ 客户端 ── NapCat / SnowLuma ── OneBot 11 HTTP ──> Spring Boot 8081
QQ 官方平台 ── WebSocket ──> 进程内 OfficialBotGateway

Spring Boot 8081
  ├─ MySQL 3306               业务数据、JWT 黑名单表、向量表、Flyway 迁移历史
  ├─ RabbitMQ 5672            六组异步任务，默认必需
  ├─ Redis 6379               共享限流、黑名单、序号、广播，可降级
  ├─ AstrBot 6185             AI 对话、摘要、日报、群聊回复
  ├─ GPT-SoVITS 8000          语音合成
  ├─ Embedding 8099          本地向量化 sidecar，可降级为关键词检索
  ├─ MinIO 9000/9001          文件上传记录，可选
  └─ 本地磁盘                 uploads、logs、data、plugins
```

Vite 代理只服务开发环境。生产部署要让前端静态文件与后端 API 同源，并转发 `/api`、`/images`、`/uploads`、`/ws/messages`。`qqai_token` 是 HttpOnly Cookie，跨域开发若拆分域名会增加 Cookie 与同源的配置成本。部署步骤见[部署与运维](deployment)。

## 三渠道接入

当前进程只启用一个 IM 渠道。后台保存的 `im.provider` 对应 `napcat`、`snowluma`、`official` 三个值，`ImChannelService` 在启动时读取生效值，修改后需要重启后端。各渠道通过 `ImGateway` 暴露发送、上传、撤回和登录能力，业务层调用统一接口，不再直接判断具体 QQ 账号类型。

| 渠道 | 进程形态 | 接入方式 | 能力与边界 |
| --- | --- | --- | --- |
| NapCat | 后端托管的本地 OneBot 11 实现 | QQ 扫码登录，OneBot HTTP 调用与 Webhook 上报 | 群聊与私聊、图片与文件、引用、合并转发、撤回同步、表情回应、戳一戳。单文件出站上限 20MB，媒体同步与应用层路由另有本地限制。 |
| SnowLuma | 由组件控制托管的本地 OneBot 11 实现，或外部独立运行 | 外部 OneBot HTTP，入站支持 Bearer 与 `X-Signature: sha1=HMAC_SHA1(accessToken, body)` 校验 | OneBot 能力复用同一适配层。要求上报自身消息，以便入站与网页发送去重。本机默认以 Explorer 启动以保持进程完整性。 |
| QQ 官方机器人 | 后端进程内 WebSocket 与 OpenAPI 网关，不占独立组件端口 | 用户配置官方机器人凭据，管理员启用当前生效机器人 | 群文本、@、图片、TTS 语音、群图片与群文件出站。单文件上限 5MB。私聊使用独立的 OpenID 收件箱。群聊支持文字合并分享，尚未接入撤回同步、原生合并转发发送、表情回应与戳一戳。 |

NapCat 与 SnowLuma 是互斥渠道，不应在同一机器人账号上并行接入。SnowLuma 组件的自动启动只在当前渠道为 SnowLuma 时发生，避免占用 `3000`、`3001`。渠道能力位以 `GET /api/system/im/status` 返回的 `capabilities` 为准，`true` 表示当前渠道已接线且代码支持。

### 官方机器人的窗口与频控

官方网关先做本地策略判断，再调用开放平台。最终是否成功仍以 QQ 开放平台的返回码为准。

- 被动回复窗口默认 60 分钟，起点是网关首次观察或入库源消息的时间。重复事件保留最早时间，不会续期。源消息时间未知时直接拒绝，不把未知当成有效窗口。
- 窗口过期不会自动改成主动消息。需要主动发送时由调用方选择主动路径，例如群文件上传本身就是主动行为，不携带引用。
- 主动消息本地滑窗默认 Bot 维度 30 条/分钟、单群 20 条/分钟、单群 1000 条/上海自然日。超限请求在本地拒绝，不发 HTTP。环境变量 `OFFICIAL_PASSIVE_WINDOW_MINUTES`、`OFFICIAL_ACTIVE_BOT_PER_MINUTE`、`OFFICIAL_ACTIVE_GROUP_PER_MINUTE`、`OFFICIAL_ACTIVE_GROUP_PER_DAY` 可覆盖。
- 同一源消息最多 5 次回复或发送序号。`OfficialReplySequencer` 在 Redis 中用 `qqai:official:seq:*` 递增，Redis 不可用时回退进程内计数。被动窗口的接收时间与主动滑窗计数则在进程内，多实例不共享，只作提前拒绝的保守护栏。
- 官方 TTS、图片与文件出站在上传或合成前预检归属、窗口与本地配额。图片附带文字时分成先图片后文字两条发送，属于两次独立结果；文字失败时图片可能已经送达。官方 TTS 对失败分支按本次请求键退还预扣积分，其他积分链路分别按各自服务规则结算。

官方图片、文件、TTS 与窗口频控的当前验证止于单元测试、HTTP mock 与只读浏览器夹具。本机没有使用真实官方群、线上凭据或出口 IP 白名单做实机联调。文档中的“已接入”指代码路径存在并受本地预检约束，不等于平台侧实测通过。

## 入站与异步任务

OneBot 渠道的消息经 RootWebhookController 或 NapCatWebhookController 接收，校验访问令牌后解析消息段。官方渠道由 `OfficialBotGateway` 维持长连接，`OfficialMessageNormalizer` 统一事件结构，再交给业务服务。`MessageService.saveMessage` 负责消息入库与去重，`(group_id, message_id)` 唯一约束与重复冲突处理保证同一上游消息只落一条。

保存成功后有三件后续动作：

1. 通过 WebSocket 广播新消息。Redis 启用时优先走 Pub/Sub 频道 `qqai:ws:broadcast`，本机直接投递一次并忽略同源回环；发布失败时调用方回退 RabbitMQ 的 Fanout 广播。
2. `kb.enabled=true` 时向 `kb.index.queue` 投递只含消息主键的任务，由消费者生成切片向量。投递失败只记日志，不影响消息入库。
3. 不再自动投递 AI 摘要。摘要改为单条按需、管理员批量作业或群日报生成，避免群活跃时长期消耗模型额度。详见[AI 摘要实装方案](ai-summary-design)。

媒体下载、语音转码、AI 摘要、广播、群日报与知识库索引分别使用六组交换机。各组队列、路由键、重试与死信处理见[消息队列指南](rabbitmq-guide)。摘要、日报与索引消费者不把远程模型或向量调用包在长数据库事务中，超时不会长期占用连接池。

## 鉴权与权限边界

登录成功后，后端签发 JWT 并写入 `Set-Cookie: qqai_token=...; HttpOnly; SameSite=Lax; Path=/`。默认有效期 24 小时，`rememberMe=true` 时默认 30 天。响应体只返回用户资料，不返回令牌。Cookie 的 `Secure` 由 `APP_COOKIE_SECURE` 控制，默认关闭只适合本机 HTTP 开发，HTTPS 部署应设为 `true`。

除浏览器 Cookie 外，`JwtAuthenticationFilter` 也接受 `Authorization: Bearer <token>`，且优先读取该请求头。JWT 含 `sub`、`uid`、`tv`、`role`、`jti`、签发与过期时间。

每个受保护请求的校验顺序如下：

1. 验签并检查过期，失败返回 401 JSON。
2. 检查 `jti` 是否在登出黑名单。
3. 用 `uid` 查数据库当前用户，要求存在且 `active=true`。
4. 比较令牌 `tv` 与数据库 `tokenVersion`，不一致即拒绝。改密、邮箱验证码重置密码、管理员重置密码都会递增版本，使旧令牌失效。
5. 以数据库中的角色作为权限来源，不信任令牌里过期的角色声明。

登出把 `jti` 失效到令牌自身 `exp`，不是固定 24 小时。失效记录同时写进程内 Caffeine、数据库 `token_blacklist` 表与 Redis `qqai:jwt:blacklist:<jti>`。查询先看本地缓存，未命中再看 Redis；Redis 关闭或异常时，单实例依靠本地缓存和数据库启动恢复语义。数据库不参与每请求查询，启动时和每小时任务会把未过期记录同步回本地与 Redis。Caffeine 是本地缓存之一，不是唯一事实来源。数据库写入失败时内存仍然生效，Redis 故障时多实例实时一致性不保证，单实例登出语义保持。

访问边界分三层：

- URL 公开范围由 `SecurityConfig` 的 `permitAll` 定义，包括登录、注册、登出、密码找回两个接口、`/api/system/health`、`/api/system/napcat/login-status`、`/api/system/component-status`、OneBot Webhook、`/ws/**`、`GET /api/avatar/**` 与头像上传目录。`/api/auth/password-reset/**` 不在 `JwtAuthenticationFilter.PUBLIC_PATHS` 中，浏览器带着已失效的旧 Cookie 调用找回接口时可能先被过滤器返回 401，清除该源站的旧 Cookie 后重试。
- 登录后可用组件列表、二维码相关接口、TTS 接口、群聊查询与 RAG 检索。`/images/**` 与 `/uploads/**` 除头像外还需通过 `MediaAccessFilter` 的对象级授权：群媒体要求绑定 QQ 对该群可见，`/uploads/tts/<ownerId>/**` 只允许本人，其余服务端中间产物仅管理员可读。管理员跳过群可见性检查。
- `/api/admin/**`、`/api/credits/admin/**`、组件启停写接口、旧启停端点、`auto-configure` 与 `/actuator/**` 要求 ADMIN。`/actuator/prometheus` 例外，允许本机回环地址或管理员读取。控制器还通过 `@PreAuthorize` 和 `SecurityHelper.requireAdmin()` 做方法级兜底。

认证失败、URL 权限不足和方法级拒绝的 JSON 形态并不完全一致。统一响应、具体状态码与权限速查见[API 接口文档](api-reference)。

前端下行 WebSocket 使用 `/ws/messages`，握手由 `JwtHandshakeInterceptor` 检查 Cookie 或 query 参数中的令牌、黑名单、用户状态和 `tokenVersion`，建连后仍要校验订阅群归属。NapCat 上行 `/ws` 使用 Webhook 令牌校验，不与浏览器登录态混用。

## 组件编排

`ComponentOrchestrator` 用 `application.yml` 中的五个描述符管理本机外部进程。启停逻辑集中在 `com.qqai.component`，业务控制器不再各自执行命令行。

| id | 显示名 | 启动形态 | 端口与探活 | 说明 |
| --- | --- | --- | --- | --- |
| `napcat` | NapCat | `DETACHED_LAUNCHER` | `6099`、`6100`，TCP `6099` | 仅当前渠道为 NapCat 时启用。工作目录由 `NAPCAT_HOME` 覆盖，默认相对 `backend/` 指向仓库同级目录。 |
| `snowluma` | SnowLuma | `DETACHED_LAUNCHER`，经 Explorer 启动 | `3000`、`3001`、`5099`，TCP `5099` | 工作目录由 `SNOWLUMA_HOME` 覆盖，自动启动可用 `SNOWLUMA_AUTO_START` 关闭。仅当前渠道为 SnowLuma 时进入登录后自动启动序列。 |
| `astrbot` | AstrBot | `SUPERVISED` | `6185`，TCP `6185` | 工作目录由 `ASTRBOT_HOME` 覆盖。对话、摘要与日报都依赖它的模型网关。 |
| `gpt-sovits` | GPT-SoVITS | `SUPERVISED` | `8000`，TCP `8000` | 解释器、安装目录与推理配置由 `GPT_SOVITS_*` 环境变量覆盖。用于 TTS，纯文本对话与群文本回复不依赖它。 |
| `embedding` | Embedding（RAG） | `SUPERVISED` | `8099`，HTTP `GET /health` | 默认自动启动，`EMBEDDING_AUTO_START=false` 后仅手动启动。`/health` 的 `not_loaded` 表示进程就绪但模型尚未懒加载。 |

统一管理接口是 `/api/system/components`。`GET` 需要登录，返回 `components`、`serverTime`；`POST /{id}/start`、`/stop`、`/restart` 仅管理员，并写审计。单个视图字段包括 `state`、`running`、`healthy`、`owned`、`pid`、`ports`、`webUi`、`autoStart`、`lastError`、`startedAt` 与 `actions.start/stop`。操作失败返回 `lastError`，随后用 `GET` 查状态，不根据 HTTP 成功猜进程已就绪。

状态含义：

- `STARTING`、`STOPPING` 是启停调用中的瞬态。重复启动或停止会被幂等处理或返回 409，具体看当前状态与操作。
- `RUNNING` 表示编排器跟踪该受管进程，且探活命令可达。启动成功后才会进入该状态；`owned=false` 可能是启动扫描时发现端口已可达而被外部启动进程占用的结果。
- `DEGRADED` 表示原本在运行、随后健康检查连续失败至少 3 次。默认每 5 秒检查一次，首次延迟约 15 秒；恢复成功会回到 `RUNNING`。编排器不自动重启进程，连续失败只做状态标记。
- `FAILED` 表示启动失败、启动超时、命令或工作目录无效、停止失败或停止超时，读取 `lastError` 区分原因。
- `STOPPED` 表示停止、未启动或当前渠道禁用该组件。端口被陌生程序占用时显式 start 返回 409，不会认领。执行停止时若非本进程拥有且未带强制参数，也可能被拒绝。

`actions.start` 与 `actions.stop` 由当前状态和探活共同计算，界面据此显示按钮。`autoStart` 来自描述符。登录接口与 `/api/auth/me` 会异步触发 `PluginEnsureService`，延迟后调用 `startAllIfNotRunning()`，按 `order` 检查 `enabled !== false && autoStart !== false` 的组件；NapCat 的 `enabled` 跟随当前渠道，SnowLuma 只在当前渠道为 SnowLuma 时参加自动启动，其余组件可在管理后台手动启动。组件进程就绪、TCP 或 HTTP 探活可达，都不等于 QQ 已登录、AstrBot 模型可调用或 Embedding 模型已加载。

旧的 `/api/system/start-all`、`stop-all` 与针对单个旧组件的启停端点仍保留但已标记废弃。它们委托统一编排器，其中 `start-all`、`stop-all` 只顺序处理 `astrbot`、`napcat`、`gpt-sovits`，覆盖不了 SnowLuma 与 Embedding。新集成统一使用 `/api/system/components`。公开的 `/api/system/component-status` 也保留兼容，按五个 `legacyKey` 返回 `running` 与小写 `status`，供登录页状态灯和旧客户端使用。

## 摘要、RAG 与插件的作用范围

AI 摘要、群日报和知识库检索是相互独立的业务链路。摘要结果写入消息的结构化字段，群日报存入 `group_digest` 并可由管理员推送到当前渠道群。知识库用本地 Embedding sidecar 生成向量，存储于 `message_embedding`，按群隔离检索；sidecar 不可用或无索引时自动走关键词召回，不阻断聊天。RAG 只是在明确开关或对应群聊、摘要路径里附带历史片段，不是通用云端知识库。

Groovy 插件是另一套机制。`AiResponsePlugin` 只对 AstrBotController 返回给网页的 AI 文本做后处理，文本处理链固定运行在内置格式整理步骤上，不能启停组件、改变渠道或改写 QQ 自动回复。它的接口、加载顺序和编写示例见[插件架构](plugin-architecture)。

## 设计取舍与已知边界

- 摘要按需触发，批量任务有全站每日额度、单批上限与幂等保护；模型失败不自动无限重试，日报技术失败重试三次后进入死信等待人工重生成。
- RAG 选本地 sidecar 与库内余弦相似度，避免把群聊原文发往云端嵌入服务，也省去向外部向量库同步的成本。代价是向量召回受单群数据量、模型加载状态与关键词清洗质量影响，日志和模型状态要一起看。
- Redis 只承担允许短暂不一致的共享状态。JWT 黑名单有数据库持久化与同步任务兜底，限流和官方序号在故障窗口回退单实例语义。需要强一致频控或多实例共享统计时，应把 Redis 作为必选基础依赖运维。
- 组件控制负责幂等启停、就绪探测、失败原因和降级状态，不承诺自动重启崩溃进程。NapCat 重启可能断开 QQ 登录，换号与掉线需在渠道页面确认。
- 各渠道能力以适配层是否接线为准。官方机器人受开放平台协议、群设置、主动消息配额与出口白名单约束，文档不把其他渠道已支持的能力类推给官方。
- 运行时配置覆盖值写入 `backend/data/application-override.properties`，初始管理员密码文件、组件日志、上传媒体也在 `backend/` 下相对工作目录的位置。启动目录变化会让这些路径指向别处，部署时固定从 `backend/` 启动。

相关文档：[API 接口文档](api-reference)、[消息队列指南](rabbitmq-guide)、[部署与运维](deployment)、[排障手册索引](troubleshooting-playbook)。
