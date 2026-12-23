---
title: API 接口文档
description: 认证、组件、摘要、RAG 与主要业务接口，含统一响应、错误码和权限边界
updated: 2026-12-21
---

## 通用约定

接口前缀是 `/api`。开发时浏览器通过 Vite 代理访问 `5173`，生产环境由反向代理把 `/api`、`/images`、`/uploads` 和 `/ws/messages` 转到后端。项目没有单独部署的 Swagger 服务，本页与各模块文档是接口索引；控制器上的路径注解和 DTO 校验是最终依据。

### 认证方式

登录成功后服务端写入 HttpOnly Cookie `qqai_token`，属性为 `Path=/`、`SameSite=Lax`、`Max-Age` 等于令牌有效期，HTTPS 部署由 `APP_COOKIE_SECURE=true` 增加 `Secure`。前端不需要也不应把令牌写入 localStorage。

接口也接受 `Authorization: Bearer <token>`。过滤器先读 Bearer，再读 Cookie。默认有效期为 24 小时，登录请求带 `rememberMe=true` 时默认 30 天。没有独立 refresh 接口；令牌过期、登出、改密或管理员重置后重新登录取得新 Cookie。

除公开路径外，后端依次检查 JWT 签名与过期、`jti` 黑名单、数据库用户仍启用、令牌 `tokenVersion` 与数据库一致，再以数据库角色建立权限。前端收到 401 应回到登录入口或清除本地用户展示，不应无限重试。

### 响应结构

多数控制器使用 `ApiResponse<T>`，HTTP 状态码与体中的 `code` 通常一致。成功体形如：

```json
{
  "code": 200,
  "message": "ok",
  "data": {},
  "status": "ok"
}
```

失败体通常为 `{"code":400,"message":"...","status":"error"}`，参数校验、业务异常或带追踪的异常还可能包含 `errorCode`、`details`、`traceId`。`null` 字段默认不序列化。以下接口直接返回其他形态，调用方要按实际响应处理：

- 过滤器与 Spring Security 的 401、403 使用 `error`、`code`、`path` 等字段，不是 `ApiResponse`。典型 401 为 `{"error":"未登录或登录已过期","code":401,"path":"/api/..."}`，缺少有效令牌或被拒绝时前端要兼容。
- `/api/astrbot/send` 成功时返回 AstrBot 结果对象，失败时可能是 `{"status":"error","message":"..."}`；它的约定与普通 CRUD 不同。
- 备份文件、CSV、JSON 导出与头像上传分别返回文件流或原始 `Map`/`Resource`，不保证带 `data` 包装。
- 知识库状态、摘要配置等接口的 `data` 已是业务对象，前端封装会自动拆包一次。

常见状态与机器码：

| HTTP | 含义 | 常见 `errorCode` 或处理 |
| --- | --- | --- |
| 400 | 参数或业务规则不满足 | `VALIDATION_ERROR`、`BAD_ARGUMENT`、`TYPE_MISMATCH`、`MISSING_PARAMETER`；邀请码、密码强度等以 `message` 为准。 |
| 401 | 未登录、令牌失效或旧密码错误 | 过滤器使用 `error`；业务接口如登录失败、改密旧密码错误返回通用 `ApiResponse`。 |
| 403 | 已登录但角色或对象权限不足 | Security 入口多为 `error` 形态；方法级拒绝可能为 `ACCESS_DENIED`；控制器自行校验时常为 `ApiResponse`。 |
| 404 | 消息、邀请码、订单或路由不存在 | `NOT_FOUND`，备份下载也可能是空响应。 |
| 409 | 状态冲突 | 组件启停冲突、批量摘要已有任务等。 |
| 413 | 上传超出限制 | 文件接口或全局异常处理返回 413，消息上传接口显式限制 50MB。 |
| 429 | 触发限流或额度 | 登录、注册、找回、摘要、群发送、TTS 等都有各自限流键。 |
| 500、502、503 | 内部错误或外部依赖不可用 | 常见 `INTERNAL_ERROR`、`EXTERNAL_SERVICE_ERROR`；以 `message` 的提示为准。 |

积分与订单还使用模块业务码。例如 `ErrorCode` 当前定义 `CREDIT_001`（积分不足）、`CREDIT_002`（重复签到）、`ORDER_001` 至 `ORDER_010`（订单不存在、状态非法、已退款、无权限、重复等）。这些码放在 `errorCode` 或业务异常体中，不等于单独的 HTTP 状态。

### 权限速查

- 公开：`POST /api/auth/login`、`/register`、`/logout`，`/api/auth/password-reset/**`，`GET /api/system/health`、`/api/system/napcat/login-status`、`/api/system/component-status`，OneBot Webhook `/`、`/webhook`、`/api/napcat/**`，上行 `/ws/**`，`GET /api/avatar/**` 与 `/uploads/avatars/**`。注意密码找回两个接口不在 JWT 过滤器的跳过名单中，带着失效旧 Cookie 调用会先得到过滤器的 401，清除旧 Cookie 后重试。
- 登录后：`/api/system/components` 的读取、`/api/system/napcat/qrcode`、`qrcode-path`、`qrcode-image`、`webui-url`、`disk-usage`、`/api/system/tts/**` 与 `convert-voice`、`/api/kb/**`、`/api/astrbot/**` 的常规聊天与资料接口、`/api/messages/**`、`/api/groups/**`、`/api/credits/**`、`/api/subscriptions/**`、`/api/user/**`。群聊消息、RAG、发送和日报另有群可见性或绑定 QQ 的 403 校验，管理员通常豁免。二维码三接口还会限流，机器人已登录时普通用户重新取码换号会被拒绝，只有管理员可继续。
- ADMIN：`/api/admin/**`、`/api/credits/admin/**`、`POST /api/system/components/**`、旧启停与 `auto-configure`、`/actuator/**`（`/actuator/prometheus` 另允许回环地址），以及 `POST/DELETE /api/avatar/**`。涉及批量摘要、摘要配置、群日报推送、模型来源、备份等写操作还有 `@PreAuthorize` 或服务层校验。
- 头像目录公开；其他 `/images/**` 与 `/uploads/**` 需要登录并过对象级授权。`/images/<mediaType>/<groupId>/**` 校验当前用户的群绑定，`/uploads/tts/<ownerId>/**` 只允许本人，`/uploads/**` 中其他服务端中间产物只允许管理员。

## 认证与账号

路径前缀 `/api/auth`。

| 方法与路径 | 权限 | 请求与行为 |
| --- | --- | --- |
| `POST /login` | 公开 | JSON：`username`、`password`、`rememberMe` 可选布尔。按 IP 与用户名组合每分钟最多 5 次，超限 429；失败 401。成功后写 Cookie，响应返回用户资料（`id`、`username`、`nickname`、`role`、`avatar`、`email`、`createdAt`、`lastLoginTime` 等），不返回令牌。 |
| `POST /register` | 公开 | JSON：`username`、`password`、`nickname` 可选、`inviteCode` 可选。成功只返回通用成功，不自动登录。 |
| `POST /password-reset/request` | 公开 | JSON：`email`。请求发送 6 位邮箱验证码；有频率限制。 |
| `POST /password-reset/confirm` | 公开 | JSON：`email`、`code` 六位数字、`newPassword`。校验验证码后写入新密码并令旧登录态失效。 |
| `POST /logout` | 公开 | 读取 Bearer 或 Cookie 中的当前令牌，将 `jti` 加入黑名单到自身过期时刻，清 `qqai_token` Cookie。过期令牌也按尽力而为处理。不会停止任何后台组件。 |
| `GET /me` | 登录 | 返回当前用户资料，字段与登录响应相近。该接口会异步触发登录后组件启动检查。 |
| `PUT /profile` | 登录 | JSON：`nickname`、`email`。更新个人资料；空白邮箱按未填写处理。 |
| `POST /change-password` | 登录 | JSON：`oldPassword`、`newPassword`。旧密码错误返回 401；成功后 `tokenVersion` 加一，当前令牌和其他端旧令牌全部需要重新登录。 |

### 密码规则

注册、用户自助改密、邮箱验证码确认新密码与管理员重置用户密码统一为 8 至 64 个字符。密码同时包含小写字母、大写字母与数字，只允许 ASCII 字母、数字及 `@$!%*?&`。只满足长度或漏掉任一类会返回 400，提示可读但不代表规则只有长度要求。

### 注册门禁与邀请码

`app.registration.enabled` 对应 `APP_REGISTRATION_ENABLED`，默认 `true`；为 `false` 时注册返回 403“注册暂未开放”。`app.registration.require-invite` 对应 `REGISTRATION_REQUIRE_INVITE`，默认 `false`。门禁关闭时客户端可不传 `inviteCode`，即使传了也不会消费；门禁开启时必须携带有效邀请码。

- 注册用户名长度为 3 至 20 个字符，重复用户名返回 400。用户名重复检查在消费邀请码之前，因重名失败不消耗次数。
- 邀请码为 8 位大写字母数字，字符集排除了容易混淆的字符；校验时去首尾空白并转大写，因此大小写不敏感。
- 邀请码由管理员创建，可设置总可用次数与过期时间。停用、过期或次数用尽都会在注册时被拒绝并返回 400；消费用条件更新原子执行，并发下每个码不超过 `maxUses`。已消耗次数不退回，用户后续被禁用或删除也不返还。
- 默认每 IP 注册频控为每分钟 5 次，由注册属性配置。适用错误文案有“需要邀请码才能注册”“邀请码无效”“邀请码无效、已过期或已用尽”。

管理员在 `/api/admin/invite-codes` 管理邀请码，见下文。

### 邮箱找回密码

`POST /api/auth/password-reset/request` 对外无论邮箱是否存在、是否唯一、SMTP 是否成功都返回通用成功，避免枚举账号。服务只给唯一且启用、绑定了规范化邮箱的账号发信；同一邮箱对应多个启用账号时不猜测投递对象。

- 验证码为 6 位数字，只保存 BCrypt 哈希，不写日志。默认有效期 10 分钟，同一用户只保留最新一条，新请求会使旧码失效。TTL 与尝试次数分别由 `MAIL_CODE_TTL_MINUTES`（默认 10）和 `app.mail.max-attempts`（默认 5）控制。
- 请求接口按 IP 每 10 分钟 10 次、按邮箱每 10 分钟 5 次限流；确认接口按 IP 每 10 分钟 20 次、按邮箱每 10 分钟 10 次限流，超限返回 429。
- 确认时验证码错误会计尝试次数，达到上限删除该码；过期、已替换或用尽统一返回 400“验证码错误或已过期”。成功后密码更新、`tokenVersion` 加一、验证码删除，所有端旧登录态失效。
- `MAIL_ENABLED` 默认 `false`。启用发信需要配置 `MAIL_HOST`、`MAIL_PORT`、`MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_FROM` 等，详见部署文档。未配置 SMTP 时请求接口仍按通用成功返回，但不会真正送达验证码，管理员查日志可见发送失败原因。

管理员重置密码走 `POST /api/admin/users/{id}/reset-password`，JSON：`newPassword`。规则同上，成功后目标用户 `tokenVersion` 加一。该接口成功响应是 `message` 字段的普通对象，不是统一 `ApiResponse`。

## 系统、渠道与组件

### 健康与渠道

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `GET /api/system/health` | 公开 | 返回 `status:"ok"`、`timestamp` 与 `napcat:"available"` 或 `"unavailable"`（失败时可带 `napcatError`）。它是后端存活及网关检查结果，不是数据库、RabbitMQ 或 Redis 的整体健康报告。 |
| `GET /api/system/napcat/login-status` | 公开 | 返回 `loggedIn`、`qq`、`nickname`。网关通过当前 OneBot 登录信息探测；接口可达不代表已登录。 |
| `GET /api/system/napcat/qrcode`、`/qrcode-path`、`/qrcode-image` | 登录 | 获取二维码数据、路径或图片；均不在公开路径中。机器人已登录且调用者不是管理员时返回 403，防止普通用户顶号换号。接口按用户每分钟 20 次限流。 |
| `GET /api/system/napcat/webui-url`、`GET /api/system/disk-usage` | 登录 | 查询 NapCat WebUI 地址与磁盘占用信息。 |
| `POST /api/system/napcat/auto-configure` | ADMIN | 按当前配置自动写入 NapCat 相关配置，写审计。 |
| `GET /api/system/im/status` | 登录 | 返回当前生效渠道、配置目标、`restartRequired`、`capabilities`、官方网关状态；OneBot 渠道附实时 `onebot` 连通性。 |
| `GET /api/system/im/admission` | 登录 | 统一登录入口描述。NapCat、官方按渠道返回二维码信息；SnowLuma 仅管理员可见，管理员得到 noVNC 或本机 WebUI 的进程注入入口，普通用户得到 `type:"none"` 与限制说明。 |

`ImChannelController` 的 `/api/admin/im/config`（GET、PUT）与 `POST /api/admin/im/test` 仅管理员。保存目标渠道需重启后端生效，`restartRequired` 为 `true` 时页面显示待重启。切换官方渠道前要先有可用的官方机器人配置。

### 组件统一接口

| 方法与路径 | 权限 | 请求与返回 |
| --- | --- | --- |
| `GET /api/system/components` | 登录 | 返回 `components` 数组与 `serverTime`。每项含 `id`、`legacyKey`、`displayName`、`capability`、`autoStart`、`state`、`running`、`healthy`、`owned`、`pid`、`ports`、`webUi`、`lastError`、`startedAt`、`actions`。统一视图没有 `status` 字段，状态看 `state`。 |
| `POST /api/system/components/{id}/start` | ADMIN | 启动指定组件，`id` 为 `napcat`、`snowluma`、`astrbot`、`gpt-sovits`、`embedding`。命令或工作目录无效、渠道禁用、端口被其他进程占用等会失败，随后用 GET 看 `lastError` 与状态。 |
| `POST /api/system/components/{id}/stop` | ADMIN | 请求体可空或 `{"force":true}`。未运行的组件无需强杀；停止等待超时会记为 `FAILED`。前端统一传 `force:true`。 |
| `POST /api/system/components/{id}/restart` | ADMIN | 先强制停止并确认探活不可达，再启动。NapCat 重启可能断开 QQ 登录。 |

状态为 `STOPPED`、`STARTING`、`RUNNING`、`DEGRADED`、`FAILED` 或 `STOPPING`。运行中的组件连续三次探活失败标记 `DEGRADED`，恢复后回到 `RUNNING`，不自动拉起新进程。`actions.start` 与 `actions.stop` 表示当前是否允许对应动作。`autoStart` 只表示描述符的自动启动偏好，实际自动启动还要满足渠道启用条件；`enabled !== false && autoStart !== false` 且符合渠道规则的组件由登录后检查依次拉起。Embedding 默认自动启动，可设 `EMBEDDING_AUTO_START=false` 改为手动。

旧端点保留兼容并已废弃：`POST /api/system/start-all`、`stop-all` 与 `start-astrbot`、`stop-astrbot`、`start-napcat`、`stop-napcat`、`start-gptsovits`、`stop-gptsovits`，均需 ADMIN 并委托编排器。`start-all`、`stop-all` 只顺序处理 AstrBot、NapCat、GPT-SoVITS，不能代替统一接口管理 SnowLuma 与 Embedding。`GET /api/system/component-status` 公开兼容，返回五个 `legacyKey` 对应的 `{running, status}`，`status` 是小写状态字符串。

### 语音与音频转换

- `POST /api/system/tts`：登录，JSON `text` 与可选 `character`。调用当前 TTS 提供方合成并结算积分，返回音频地址等字段，失败分支按服务规则退费。`GET /api/system/tts/characters` 返回角色列表与当前偏好；`POST /api/system/tts/switch-character` 接收 `character` 切换当前用户偏好。
- `GET /api/system/tts/endpoints`、`POST /api/system/tts/endpoints/reset`：仅管理员，查看或清空 GPT-SoVITS 多端点分配的已加载角色记忆。手工重启推理实例后可重置，避免后端误以为权重仍匹配。
- `POST /api/system/convert-voice`：登录，JSON `path` 指向已下载的 AMR/SILK 语音，转为浏览器可播放的 MP3，返回转换结果。

## 消息、摘要、日报与知识库

### 消息与普通群聊

消息列表、删除、媒体清理、已读状态等接口在 `/api/messages`，大多依赖当前登录用户对目标群的绑定可见性。常用读取接口：

- `GET /api/messages/group/{groupId}`、`/group/{groupId}/paged?page=&size=`、`/group/{groupId}/before?beforeRecvMs=&beforeId=&size=`、`/group/{groupId}/since?afterId=`，支持可选 `selfQq`。
- `GET /api/messages/recent-groups`、`GET/POST /api/messages/read/{groupId}`、`POST /api/messages/seen/{groupId}`、`GET /api/messages/unread/{groupId}?selfQq=` 管理会话与未读。读取类标记与写入类操作分开。
- `POST /api/messages/upload` 接收 multipart `file` 与 `fileType`（`IMAGE`、`VIDEO`、`AUDIO`、`FILE`），单文件上限 50MB，依赖 MinIO；`POST /api/messages/send-with-file` 是带本地文件记录的消息入库接口，不等于群机器人直接发送消息。

群发送与渠道能力相关接口在 `/api/groups/{groupId}`：

| 接口 | 当前行为与限制 |
| --- | --- |
| `POST /send` | JSON：`text`、`replyToId` 可选、`atQqs` 可选数组。文本非空或 `atQqs` 非空至少满足一个，文本最多 2000 字；`replyToId` 是数据库自增 id，必须属于该群。每用户每分钟 10 次，与媒体发送、官方 TTS 共用 `group-send:<userId>` 键。需群可见性。 |
| `POST /send-media` | multipart：`file`、可选 `text`、`replyToId`、`atQqs`。文件上限取当前渠道能力与 20MB 的较小值；OneBot 渠道支持 20MB，官方渠道为 5MB。官方渠道的图片与文字分开发送，文件属于主动发送。 |
| `POST /send-forward` | JSON：`messageIds`，数据库 id 数组，最多 20 条。仅 OneBot 渠道接线，官方返回不支持。 |
| `POST /poke` | JSON：`userQq`。仅 OneBot 渠道支持，官方不支持戳一戳。 |
| `POST /messages/{messageDbId}/reaction` | JSON：`emojiId`、`set`。设置或取消表情回应，仅 OneBot 渠道支持。 |
| `POST /send-tts` | JSON：`text` 最多 500 字、`character` 可选、`replyToId` 可选数据库 id。官方群语音接口，要求调用者是管理员或拥有该官方群绑定权限；扣费并限流，合成或发送失败的分支按请求键退还本次预扣积分。 |

`POST /api/groups/{groupId}/send` 以当前机器人账号身份发群消息，网页用户身份只用于权限和审计。本地不直接插入一条发送记录，OneBot 渠道依赖机器人自身消息回传入库，官方渠道由网关维护出站与回显。当前渠道不支持的段类型会返回可读错误。

### AI 摘要

摘要总开关、每日额度与长度等运行时值通过管理员配置，默认 `ai.summary.enabled=true`、`dailyLimit=300`、`minLength=8`、`maxInputChars=12000`。关闭总开关后单条、批量与日报接口都拒绝。运行时值修改后立即生效并写入覆盖配置。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /api/messages/{id}/summarize?force=false` | 登录 + 群可见性 | 单条按需摘要。已有结构化摘要且 `force=false` 返回 `data.status:"cached"`、`cached:true` 与 `summary`，不计限流；真正调用模型前按每用户每分钟 10 次限流，缓存命中不计。没有可摘要文本返回 400；模型调用失败返回 503。成功后写消息的摘要、标签、情绪等字段并广播消息更新。 |
| `POST /api/messages/process` | ADMIN | 批量投递 JSON：`groupId`、`start`、`end`、`limit`、`minLength`、`onlyText`。`groupId` 与 `start` 至少给一个；时间支持 `YYYY-MM-DD` 或 `YYYY-MM-DD HH:mm:ss`。`limit` 默认 100，管理员上限 2000；`onlyText` 默认 `true`，只选类型为 TEXT 且正文不以 `[` 开头的未处理消息；`minLength` 传正整数时覆盖默认最短长度。返回 `queued`、`skipped`、估算 token 与分钟数、剩余额度。 |
| `GET /api/messages/process/status` | ADMIN | 返回 `queueDepth`、`processing`、`batchSize`、`batchDone`、`doneToday`、`totalPending`、`running`、`config`。进度以本批完成数判断，不只依赖队列深度。 |
| `POST /api/messages/process/stop` | ADMIN | 清空 `ai.analysis.queue` 丢弃尚未投递任务，保留死信队列；返回 `purged` 并写审计。已在模型调用中的少量任务不保证同时中断。 |
| `GET /api/messages/search?groupId=&tag=&keyword=&limit=50` | 登录 + 群可见性 | 标签与关键词至少提供一个。标签命中为空时可退化为关键词，结果含消息基础字段、`contentSnippet`、`aiTags`、`aiSummaryShort`、`aiSentiment` 等。未绑 QQ 或无群权限返回 403。 |

单条接口不占批量作业的每日额度字段，但也受总开关、模型可用性与个人每分钟 10 次限制。批量投递前检查白名单、全站每日已完成数与队列积压，单批数量同时受剩余额度约束。队列消费者另有防重入判断，摘要失败重试三次后进死信，`message.processed` 保持 `false`，不会自动无限重试。具体模型选择、解析与失败语义见[AI 摘要实装方案](ai-summary-design)。

### 群日报

所有日报接口都在 `/api/groups/{groupId}` 下。生成与读取先检查当前用户群访问权限与摘要白名单，`enabled=false` 或群不在白名单返回 403；`push` 额外要求 ADMIN。

- `POST /digest?date=YYYY-MM-DD&force=false`：同步生成或读取某日日报，`date` 省略为今天。当天已有记录且未强制时直接返回已有内容；`force=true` 重算并覆盖同一 `(groupId, date)` 记录。等待模型返回，耗时可能较长。
- `POST /digest/async?date=YYYY-MM-DD&force=false`：校验后把 `{groupId,date,force,requestedBy}` 投递到 `group.digest.queue`，立即返回 `status:"queued"`、`groupId`、`date`、`force`。结果由消费者写入，需轮询最新或历史日报。
- `GET /digest/latest`：返回最新日报；从未生成时 `data` 为 `null`，不是错误。
- `GET /digests?limit=30`：按日期倒序返回历史，`limit` 收敛到 1 至 200。
- `POST /digest/push?date=YYYY-MM-DD`：仅管理员，把已有日报文本通过当前 IM 网关发到该群。只推送不生成，当天没有记录返回 400；发送失败返回 503，成功与失败都写审计。它不依赖 NapCat 专用接口，渠道由当前 `ImGateway` 决定，返回体沿用统一字段名，失败时以网关给出的具体原因为主。

定时生成由 `ai.summary.digest-cron` 六段 cron 控制，保存配置后动态重注册；`digest-groups` 为空时目标为当天有消息的群，否则只取列出的群。定时任务只投递生成任务，不自动向群里推送。具体输入裁剪、模型 tag 与解析见摘要文档。

### 知识库检索与索引

| 方法与路径 | 权限 | 请求与返回 |
| --- | --- | --- |
| `GET /api/kb/search?q=&groupId=&selfQq=&topK=5&neighbors=false` | 登录且有该账号的群访问权限 | `q`、`groupId`、`selfQq` 必填，官方群用 `official`。默认返回 5 个锚点，每项含 `messageId`、`sendTime`、`sender`、`content`、`score`。开启 `neighbors` 会附加同群同账号的邻域，不改变锚点排名。 |
| `GET /api/kb/evidence?groupId=&selfQq=&messageId=` | 同上 | 用引用的消息主键读取当前可见原文，返回 `messageId`、`sendTime`、`sender`、`content`。无权限返回 403，消息已不可用、群或账号不匹配返回 404。成功响应禁止缓存。 |
| `GET /api/kb/status?groupId=` | 登录 | 返回 `enabled`、`model`、`dim`、`chunks`，带 `groupId` 时还返回该群 `eligible`、`indexed`、`pending`、`chunks`；控制器另外固定附带 `mode:"hybrid"`、`vector:true`、`finalK`。`vector:true` 是期望能力描述，不是实时健康探针，需结合组件 `embedding` 的运行态与前端“关键词兜底”提示解读。 |
| `POST /api/kb/reindex?groupId=&start=&end=&limit=1000` | ADMIN | `groupId` 必填；`start`、`end` 为 ISO 本地时间，例如 `2026-12-01T00:00:00`；`limit` 收敛到 1 至 5000。按时间范围选有效消息并投递 `kb.index.queue`，只返回 `queued` 条数，不等待向量全部生成。知识库关闭时返回 0。 |
| `GET /api/kb/vector-health` | ADMIN | 返回向量总数、失效分类（源消息缺失/已删除/已撤回/已归档）、模型或维度不一致数、Top 10 群/账号/模型容量和最近巡检结果。默认缓存 60 秒，不修改数据。 |
| `POST /api/kb/vector-cleanup` | ADMIN | 分批删除消息事实源已失效的向量，返回 `deleted`、`batches`、`completed` 和 `lastCleanupAt`。只处理源消息缺失、删除、撤回或归档的切片，不按重复文本去重。 |
| `GET /api/kb/vector-shadow` | ADMIN | 返回 Qdrant 是否启用/可用、当前模式（`MYSQL`/`SHADOW`/`QDRANT`）、Collection、模型版本和影子对比统计。统计包含比较次数、Top-1/Top-K 一致率、平均重合数及最近两侧 Top-1 消息 ID，不含查询正文或 API Key。 |
| `POST /api/kb/vector-ops/reconcile` | ADMIN | 立即执行 MySQL 有效切片数与 Qdrant Collection 元数据点数的轻量对账，并刷新 Outbox 积压/失败指标。返回两侧数量、漂移、阈值、最近检查时间和健康状态；不删除数据。 |

知识库没有单独的 `/api/kb/ask` 接口。问答在已有对话链路中发生：网页 AI 对话在勾选“引用群历史”且带 `groupId` 时检索，成功返回 `citations`；群内 @ 回复、单条摘要之外的分析背景和群日报历史输入由各自开关控制。见[知识库（RAG）接入方案](rag-knowledge-base-design)。

## AI 对话与官方机器人绑定

`/api/astrbot` 下是网页 AI 对话与辅助分析接口。常规聊天需要登录，带 `groupId` 还会检查该群访问权限，管理员豁免。

- `POST /api/astrbot/send` 接受 JSON 字段 `message`、`conversationId`、`groupId`、`selfQq`、`userQq`、`userNickname`、`model`、`imageUrls`、`config_name`、`config_id`、`useKb`。群会话须带接收账号，官方群用 `official`。消息和图片都为空时返回 400。
- `useKb=true` 时先检索同群同账号的记录。命中时返回本轮证据 `citations`。知识库关闭、无命中、检索异常时分别返回 `kbStatus` 值 `disabled`、`empty`、`unavailable`，同时返回 `status=ok`、提示文字 `data`、空引用和 `cost=0`。这些分支不创建会话、不调用生成模型、不冻结积分。
- `POST /api/astrbot/send-with-image` 使用 multipart，字段包括 `file`、`message`、`conversationId`、`groupId`、`selfQq`、`userQq`、`userNickname`、`model`、`useKb`。群历史选项与文字提问相同。
- `POST /api/astrbot/analyze`、`POST /api/astrbot/analyze-selected`：按群消息或选中消息做六维分析；开启 `kb.analysis-history` 时附带本群历史背景，检索失败不阻断分析。`/callback` 供 AstrBot 回调，不走上述网页聊天的 Cookie 约定。
- `GET /api/astrbot/status`、`/models`、`/personas`、`/conversations**`、`POST /persona`、`POST /set-model`、`POST /personas/sync`、`POST /conversations`、`PUT /conversations/{id}/title`、`POST /conversations/{id}/archive`、`DELETE /conversations/{id}`：查询模型、人格、会话与切换操作。管理员模型来源与配置同步在 `/api/admin/astrbot/config/**`。

官方机器人用户自助接口：

- `GET /api/user/official-bot`：读取当前用户保存的官方机器人配置，敏感字段以掩码或已配置标记返回；`PUT /api/user/official-bot` 保存表单；`POST /api/user/official-bot/activate` 把本人配置设为生效官方机器人并完成必要校验。离线态凭据以 AES-GCM 密文存储，具体字段以 DTO 和页面提交为准。
- `POST /api/user/official-bindings/code`：为当前用户生成官方群绑定码，新码会使本人此前未使用的旧码失效；在官方机器人会话中提交该码可把群 `group_openid` 绑定到网页用户。`GET /api/user/official-bindings` 列出本人已绑定的官方群。官方群以 `group_openid` 标识，网页访问官方群和人工发送依赖绑定权限，机器人所有者另由 `ensureActiveOwnerBinding` 自动拥有已接入群绑定。
- 管理员用 `GET /api/admin/im/official-bots` 查看所有用户提交的机器人配置，`POST /api/admin/im/official-bots/{userId}/activate` 启用指定配置。当前只支持一个生效的官方机器人，切换后需按页面提示确认网关状态。

## 积分、订阅与订单

### 用户侧

- `/api/credits/balance`：查询余额、累计收支、今日签到状态、连续天数、签到可得积分与月卡加成。每日额外积分由签到发放，不再由月卡登录自动发放。
- `POST /api/credits/sign-in`：执行当日签到，返回本次总积分、基础分、月卡加成、连续天数与新余额；重复签到返回业务错误 `CREDIT_002`，积分不足等场景见 `CREDIT_*`。`GET /api/credits/sign-in/status?range=7` 查看签到日历；`GET /api/credits/transactions`、`/trend?days=7`、`/rewards` 查看流水、趋势与奖励。积分相关失败码可直接取响应体的 `errorCode`/`code`。
- `/api/subscriptions/plans` 返回直购档位、月卡档位与当前折扣配置。`POST /api/subscriptions/purchase` JSON：`planCode`、`paymentMethod` 可选，默认 `MANUAL`。当前流程创建待管理员确认的订单，并不发起真实第三方支付；响应含 `orderNo`、`status`、`price`、`creditAmount`。月卡权益与签到加成以 `credit_rule` 当前配置为准。
- `GET /api/subscriptions/orders?page=&size=&status=`、`GET /api/subscriptions/orders/{orderNo}`、`POST /api/subscriptions/orders/{orderNo}/cancel`、`/refund-request`、`/dispute`：查看本人订单、取消、申请退款或申诉；申请接口 JSON 可传 `reason`。非本人订单受权限校验。管理员对退款、纠纷、到账有独立处理接口。

### 管理侧

`/api/credits/admin` 下管理员可读取和修改规则、列表用户积分、导出、人工调整、查流水，以及通过 `/cash` 记账、`/cash/summary` 查汇总。关键接口有 `GET/PUT /rule`、`GET /user-credits`、`POST /adjust`、`GET /transactions`、`GET/POST /cash`。人工调整与规则修改要填原因或完整新值，服务端记审计。成本风控只读查询为 `GET /risk/summary?userId=` 与 `GET /risk/incidents?userId=&from=&to=&page=&size=`（完整前缀 `/api/credits/admin`）：前者返回生效阈值、今日吸收/赠送/计费口径成本、在途冻结、进程指标与可选单用户熔断状态；后者按结算时间倒序分页返回付费实际成本大于实收的吸收事件，最多查询 366 天、每页最多 100 条。两者都要求 ADMIN，匿名 401、普通用户 403。新付费 AI 调用触线时 `/send` 返回 HTTP 429，分析接口返回 JSON `status=error`、`errorCode=AI_COST_GUARD_OPEN` 与 scope/阈值/重置时间 `details`。

订单管理使用同一前缀：

- `GET /orders` 支持 `orderNo`、`keyword`、`status`、`start`、`end`、`minPrice`、`maxPrice`、`page`、`size`；`GET /orders/export` 按相同筛选导出；`GET /orders/{orderNo}` 与 `GET /orders/pending-count` 查看详情与待处理数量。
- `POST /orders/manual-create` 创建已支付订单，适合线下收款补录；`POST /orders/{orderNo}/approve-payment` 确认待支付订单并发放权益；`cancel` 取消；`refund` 退款；`resolve-dispute` 处理申诉；`approve-refund`、`reject-refund` 处理用户退款申请。请求体中的 `reason`、比例与金额按 DTO 校验，非法状态返回 `ORDER_*` 业务码，不重复发放权益。

## 管理配置与备份

以下路径均要求 ADMIN，除特别说明外返回 `ApiResponse`。

| 接口 | 用途 |
| --- | --- |
| `GET /api/admin/invite-codes`、`POST /api/admin/invite-codes`、`POST /api/admin/invite-codes/{id}/revoke` | 列出最近 100 条邀请码（创建时间倒序）、创建、停用。创建体为 `maxUses`（1 至 1000，默认 1）、`expiresAt` 可选且须晚于当前时间、`note` 可选。停用不删除记录，保留已用次数。 |
| `GET /api/admin/users`、`GET /api/admin/users/export` | 分页查询与导出用户，筛选含 `keyword`、`role`、`active`、排序 `sort`、`order`；返回还会带可用管理员数。导出返回 CSV 字节流。 |
| `PUT /api/admin/users/{id}/role`、`PUT /api/admin/users/{id}/active`、`DELETE /api/admin/users/{id}` | 修改角色、启禁用、删除。请求体如 `{"role":"ADMIN"}`、`{"active":false}`。系统始终保留至少一位可用管理员，违反时返回 400；这些动作返回 `message` 或 `error` 的普通对象，不统一包 `ApiResponse`。 |
| `GET/PUT /api/admin/ai-summary/config` | 读取或部分更新 `enabled`、`dailyLimit`、`minLength`、`maxInputChars`、`groupWhitelist`、`digestCron`、`digestGroups`。更新写审计与覆盖文件，立即作用于摘要、日报与调度器。 |
| `GET/PUT /api/admin/ai-reply/config` | 查询与更新 AI 自动回复、群聊回复相关运行时开关。默认自动回复关闭，修改后由触发链读取。 |
| `GET /api/admin/config`、`PUT /api/admin/config` | 读取非敏感运行配置或提交键值更新；敏感项不回显，落盘与生效方式与摘要设置相同。 |
| `POST /api/admin/backup`、`GET /api/admin/backup/list`、`GET /api/admin/backup/{fileName}/download`、`DELETE /api/admin/backup/{fileName}` | 触发数据库逻辑备份、列出、下载与按白名单文件名删除备份。备份目录默认相对 `backend/` 的 `data/backups`，与脚本备份目录不同；不包含上传媒体与配置，完整恢复见部署文档。 |
| `GET /api/admin/archive/preview?days=90`、`POST /api/admin/archive?days=90` | 预览和执行逻辑标记归档早于指定天数的消息，数据仍保留在热表。它与媒体文件保留策略是两回事；归档不是删除，RAG 与搜索会跳过归档消息。 |
| `GET /api/messages/archive/cold/stats`、`POST /api/messages/archive/cold`、`POST /api/messages/archive/cold/restore` | 查看冷热分离统计、把早于指定天数的消息分批搬到 `messages_archive`，以及按需回搬。请求参数为 `days`、`batchSize`、`maxBatches`，都以 0 取服务端默认值；只有 MySQL 支持冷表。 |
| `GET /api/admin/logs`、`GET /api/admin/audit-logs` 及 `/export` | 查询应用日志与审计日志，支持分页筛选与导出；审计包含组件操作、邀请码、摘要批量和推送等。 |

管理员还可以通过 `GET /api/admin/metrics/summary` 查看进程启动以来的 AI、入站、回复、TTS 与 `creditRisk` 摘要指标，通过 `/api/admin/media-duration/backfill` 触发媒体时长回填，通过 `/actuator/health` 的登录管理员 Cookie 查看依赖健康；这些运维入口的默认值、日志位置与备份恢复流程见[部署与运维](deployment)和[排障手册索引](troubleshooting-playbook)。信用风控计数器为 `qqai.credit.settled.credits`、`qqai.credit.charged.credits`、`qqai.credit.absorbed.credits`、`qqai.credit.absorbed.events`、`qqai.credit.sponsored.credits`（按 `service=chat|analyze` 等标签），通过 `/actuator/prometheus` 采集；进程重启归零，持久日汇总看管理端风险摘要。
