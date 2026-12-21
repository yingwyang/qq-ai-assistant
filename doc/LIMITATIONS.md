# 严重缺点与风险清单（2026-12-13）

> 面向答辩与后续迭代：只列**已核实**的问题，每条给出代码位置、影响、缓解建议与「答辩口径」。
> 规模基线：后端 254 个 Java 文件 / 约 4.1 万行；前端 45 个 Vue + 35 个 JS；后端全量测试 **581 项**全绿（2026-12-13）。

## 〇、2026-11-24 / 11-25 已修复

**2026-12-08 缺陷排查修复（commit `1c89cd6`）**

- **`/group/{id}/paged` 分页吞行（已修）**：默认分支为了「多取 1 条判断 hasMore」把 `PageRequest` 写成 `of(page, size+1)`，偏移量变成 `page*(size+1)`，每翻一页整体后移一行。实测 680 条的群走 14 页只拿到 667 条，且从第 2 页起逐页与库不一致。改法：新增 `common/OffsetLimitPageable`（偏移量与 LIMIT 解耦，`offset=page*size`、`limit=size+1`），复验 680/680 逐页匹配；`page<0` 显式 400。回归测试 `MessageControllerPagedOffsetTest`(3) + `OffsetLimitPageableTest`(4)。
- **`/api/messages/download` 的 `/uploads/**` 越权（已修）**：该分支只校验「已登录」，`/uploads/tts/<他人的 uid>/cache/*.wav` 与 `archive/outbound/chat-tmp` 等中间产物任意用户可下载（实测 uid25 读 uid3 的合成语音返回 200，而静态 `/uploads/**` 走 `MediaAccessFilter` 是 403）。改法：下载端点按 `MediaAccessFilter` 口径收紧——`/uploads/tts/<uid>/` 仅本人、其余 `/uploads/**` 仅 ADMIN、头像仍 403。回归测试 `MessageControllerDownloadAclTest`(5)。
- **同时核对通过的项**：401/403 边界（未登录、过期 tv、他人群）、群 ACL 一致性（`members/unread/read/since/summarize` 对外群均 403）、登录限流（5 次后 429）、路径穿越（`..`/URL 编码/绝对路径均 400）、`search` 的 `%` `_` 已转义。
- **JWT 角色改为以库为准（已修）**：`JwtAuthenticationFilter` 原先直接信任 token 里的 `role` 声明建 principal 与 `ROLE_` 权限；实测「uid25（库里 USER）+ 伪造 role=ADMIN 的 token」可调管理端接口。现在 `AuthSnapshot` 投影带 `role`，认证时用库里的角色覆盖声明（空则按 USER），并删掉没人调用、只鼓励信任声明的 `JwtUtil.getRoleFromToken`。复验：`claimAdmin=403 / admin=200 / user=403`。回归测试 `JwtAuthenticationFilterRoleTest`(2)。
- **`getFileInfo` 区分 404 与 500（已修）**：原 `catch (Exception)` 一律返回 404「文件不存在」，会把库/存储故障报成文件不存在。现在 `FileStorageService.getFileRecord` 抛 `NotFoundException`（404 走全局处理器），其余异常记日志并 500。回归测试 `MessageControllerFileInfoTest`(5，含 `notFoundBubblesToGlobalHandler`)。

**渠道能力补齐（11-25）**

- **撤回同步**：`notice.group_recall` → `messages.recalled/recalled_at` 软标记 → WS `message_recalled`，前端显示「该消息已被撤回」；NapCat / SnowLuma 实测，官方无此事件。
- **私聊**：会话 id `private_<对方QQ>`，文本/图片/语音/文件全部支持；图片存 `/images/image/private_<QQ>/`，语音转 mp3；官方渠道无 QQ 号，不支持。
- **群文件/图片发送**：`send-media` 经 `ImGateway` 按渠道分发；NapCat/SnowLuma 走 `upload_group_file` / `upload_private_file`（上限 20MB），官方群走 `POST /v2/groups/{openid}/files` 上传后发 `msg_type=7`（上限 5MB，网页附件按钮按 `capabilities.maxUploadMb` 显示）。图片段可带回复；文本与媒体在官方不通同条时顺序发送。
- **合并转发发送**：多选 ≤20 条 → `send_group_forward_msg`；媒体转占位文本。
- **表情回应**：`set_msg_emoji_like` 出站 + `group_msg_emoji_like` 入站；只存按 emoji 的聚合计数。
- **戳一戳**：`send_group_poke`（SnowLuma 回退 `group_poke`）出站；入站 notify/poke 走 WS 提示。
- **能力位语义收紧**：`Capabilities` 15 位，true 必须等于「代码已接线且渠道支持」，未实现一律 false，前端据此显隐按钮。

**渠道侧剩余限制（11-25）**

- 表情回应只存聚合计数，无法展示「谁贴的」（notice 不带用户身份）。
- 私聊会话需先收到对方消息才会出现在侧边栏，没有「新建私聊」入口。
- 私聊媒体为同步下载（群聊走 RabbitMQ 异步），私聊量大时需改造。
- 官方渠道已支持群文本/@/图片/语音/群文件发送（单文件 5MB）；仍不支持撤回/私聊/合并转发/表情/戳一戳，前端已按能力位隐藏而非报错。

- **AppSecret 静态加密**：新增 `security/SecretCipher`（AES-GCM，密文前缀 `enc:v1:`），保存即加密、读取即解密，启动时 `OfficialSecretMigration` 把历史明文就地加密（实测加密 1 条，接口掩码仍为明文前后 4 位）。
- **JWT 黑名单持久化**：新增 `token_blacklist` 表，登出写库，启动时载入内存；实测「登出 401 → 重启后仍 401」，日志 `JWT 黑名单已从数据库恢复 1 条`。
- **官方网关 session resume**：保存 `session_id + lastSeq`，重连先发 op=6，6 秒无 READY/RESUMED 回退 Identify；op=9 清空 session。
- **TTS 端点池与跨客户端协调（2026-12-21 复核）**：`GptSovitsService` 支持从 `gpt-sovits.api-urls` 构建多端点池，每端点独立加锁并带排队超时；角色固定分配到端点，多个端点需要各自可独立运行的 GSV 实例。单端点被 qq 后端与 DSH v1.2.4 共用时，两端通过 `${model-root}/.gsv-coordination` 的端点级跨进程目录锁和共享权重状态协调，锁覆盖「切权重 → 全部合成」，带心跳、陈旧锁接管与等待超时，解决双方私有缓存失步和请求交错串音色。剩余边界：目录锁只适用于同一主机本地文件系统；未接入该协议的第三方直连客户端仍需改协议或隔离实例。
- **多账号前端慢响应（2026-12-21 收口）**：`AstrBotChat` 的会话详情/新建/删除/发送/分析，以及 `useChatDigest`、`useChatMessages` 的日报/分页/增量请求均绑定当前 `userId + groupId + selfQq` 作用域和请求序号；切群/切账号立即清空旧可见状态，旧响应不能覆盖新作用域或 localStorage。真实浏览器双账号延迟注入回归通过。剩余边界：历史 7 条无法判定的旧群会话继续隐藏；11 条证据完整的旧日报已通过 V8 按固定 ID 显式回填，不扩大自动猜测范围。
- **AI 计费与回复一致性（2026-12-17，V5）**：网页 `/send` 与 `/analyze`、`/analyze-selected` 改为先预授权、成功后结算、失败释放，结算成功才保存/交付真实回复或分析。`user_credit.frozen_balance` 记录在途冻结，`credit_reservation` 记录 HOLDING→SETTLED/RELEASED 与真实费用；账户/预授权悲观行锁保证并发不超卖、同一预授权重复结算不二次扣费，租期默认 15 分钟并定时回收崩溃遗留。可用余额约束同时保护管理员调账、订单退款扣回和其它消费，不能花掉别的请求正在冻结的积分。剩余边界：聊天预授权是“预估费用 × 4”的上限尝试（可用余额不足时封顶到可用额）；实际生成费用高于冻结时先从其它可用余额补收，再不足的部分才由平台吸收并在流水备注记 `/WAIVED:<差额>/ACTUAL:<真实值>`，所以它阻止零余额白嫖和无限透支，并不保证每笔极端长回复的成本 100% 回收。
- **AI 成本风控与 BYOK 一致性（2026-12-17，V6）**：`credit_reservation.quoted_cost` 保留发起时报价；管理员免费/配额/封顶结算仍保存计费口径影子成本并归入计划内赠送，付费请求实际成本 > 实收的部分进入坏账。`CreditRiskService` 日汇总账本（MySQL/H2）并导出 `qqai.credit.*` 指标；新付费预授权在锁定账户后检查全站/单用户吸收额，达到可配置阈值返回 429+`AI_COST_GUARD_OPEN`，赠送路径不拦截，次日重置。后台「用户积分」新增只读 AI 成本风控卡，展示吸收/限额、赠送、计费成本、在途冻结和分页坏账事件，可跳转用户资金流水。BYOK 判定统一用于网页聊天、群聊分析与选中分析，响应 `billing` 可解释；`default`/空模型与掩码 Key 仍按平台计费。剩余边界：模型实际费用生成后才可知，熔断只阻止新增，已放行的并发/长请求仍能令吸收额越过阈值（页面与摘要同时展示在途数量/冻结额参考）；熔断阈值是环境变量而非在线表单，调整需重启；指标为进程累计重启归零，持久审计以预授权账本为准。

## 一、安全（P0）

### 1. 官方机器人 AppSecret 静态存储（已加密，仍需密钥管理）
- 现状：AES-GCM 加密落库（`enc:v1:`），历史明文已迁移；密钥来自 `app.secret-key`，缺省回退 `jwt.secret` 的 SHA-256。
- 剩余风险：密钥与密文同机存放时，主机失陷仍可解密；没有密钥轮换流程。
- 后续：接入 KMS/环境密钥托管，增加密钥版本号与轮换脚本。
- 答辩口径：先讲「掩码只解决回显」，再讲「AES-GCM + 启动迁移」的落地方式。

### 2. JWT 登出黑名单（Redis 共享，DB 持久化兜底）
- 现状：`token_blacklist` 表 + 进程内 Caffeine + Redis（`qqai:jwt:blacklist:<jti>`，TTL 对齐 token 过期）；登出写三处，本地未命中查 Redis，启动/每小时从 DB 同步回 Redis；Redis 不可用回退本地缓存 + DB。
- 剩余风险：Redis 关闭或故障时退化为单实例语义（A 实例登出、B 实例可能仍认）；本机 Redis 仅回环监听且未设口令；跨实例强一致需保证 Redis 可用。

### 3. 限流器（Redis 共享计数，故障回退内存）
- 位置：`common/RateLimiterService.java`。
- 现状：启用 Redis（默认）时用 Lua 原子执行 INCR + 首次 EXPIRE，key `qqai:rl:<windowMinutes>:<key>`，多实例共享同一计数；Redis 不可用/关闭时回退 Caffeine 固定窗口（只在本实例有效）。
- 剩余风险：Redis 故障期间回退内存，重启清零、多实例各自计数；Redis 仅本机无口令。

### 4. 注册无邮箱验证（已补可选邀请码与邮箱找回密码）
- 位置：`controller/AuthController.java` 注册接口（IP 限流 + 可选 `app.registration.require-invite` 邀请码，默认关闭）。
- 找回密码：已实现「绑定邮箱 + 6 位验证码」自助重置（`/api/auth/password-reset/request`、`/confirm`）；需管理员在 `.env` 配置 `MAIL_*` SMTP，且账号须在「个人中心」绑定唯一邮箱；默认未开启注册邮件验证。
- 影响：可批量注册刷新人额度（缓解：开启邀请码）；未绑定邮箱的用户仍需管理员后台重置密码。
- 缓解：开启邀请码 + SMTP 邮箱找回 + 后续注册邮箱验证。

### 5. 单实例、无租户隔离
- 现状：`ADMIN/USER` 两角色；所有用户共享同一 MySQL、AstrBot、GPT-SoVITS。
- 影响：无法多客户隔离；一个客户的重负载会影响所有人。
- 缓解：共享 `tenant_id` 或每客户独立部署（历史方案见 `doc/ENTERPRISE_GRADE_PLAN.md`）。

## 一.1 性能（2026-12-05 初步优化）

- **深分页已改 keyset**：新增 `/messages/group/{id}/before`，实测 page=1000 从 0.19s 降到 0.015s（约 12 倍）；旧 `/paged` 保留兼容。
- **WS 广播已改倒排**：`groupSessions` 只遍历群订阅者，复杂度从 O(全部会话) 降到 O(群订阅数)。
- **搜索已接 FULLTEXT(ngram)**：启动时自动建索引，命中走倒排；索引缺失/单字仍回退 LIKE + 30 天窗口，详见 `doc/PERFORMANCE.md`。
- **列表默认不 COUNT**：`/paged` 默认 `withTotal=false`，用 `hasMore` 判断；需要精确总数时显式传参。
- **媒体按哈希去重**：`media_objects` 表按 (群, 类型, SHA-256) 复用文件，仅同群范围。
- **音视频时长依赖本机 ffprobe**：媒体落盘后同步探测一次（5s 超时）写入 `messages.media_duration`；`ffmpeg.probe-path` → ffmpeg 同目录 `ffprobe.exe` → PATH 三级解析都找不到时只跳过时长，消息与播放不受影响。
- **TTS 吞吐仍为 1**：全局权重是正确性约束；并发需多实例或每请求带权重。
- **消息分区未做，改用冷表**：唯一键 `(group_id,message_id)` 不含时间列，MySQL 分区被挡住；已实现 `messages_archive` 冷热分离（保留期外整行搬迁、翻页自动补位），见 `doc/PERFORMANCE.md` §1.8。默认 `archive.cold.enabled=false`，需按部署开启。

## 二、数据与架构（P0）

### 6. 数据库结构迁移（已修复，2026-12-15）
- 原问题：`spring.flyway.enabled=true` 但 `db/migration` 目录 **0 个脚本**，schema 实际由 `ddl-auto=update` 维护；生产库结构不可复现，改列/索引只能手工 `ALTER`。
- 现状：新增 `V1__baseline.sql`（31 张表 / 415 列，从生产库导出），`baseline-on-migrate=true`、`baseline-version=1`，`ddl-auto` 默认改为 `none`；生产库启动时写入 `BASELINE` 记录，新库由 Flyway 建表。详见 `doc/DB-MIGRATIONS.md`。
- 已验证：全新库 31 表建表成功、已有库基线化不重复执行、生产库健康检查 200 且行数不变、生产库与基线 415 列逐列一致、后端全量测试通过。
- 剩余风险：Flyway 9.22.3 对 MySQL 9.5 会打「版本未测试」警告（实际 baseline/migrate/validate 均通过）；大表在线变更仍需 gh-ost/pt-osc；初始数据（积分规则等）尚未收敛成迁移脚本。

### 7. 关键状态仍有部分在单进程内存
- 已外置到 Redis：JWT 黑名单、限流计数、官方 `msg_seq`、前端消息广播（Pub/Sub 跨实例；发布失败/关闭时回退 RabbitMQ）。
- 仍在进程内：WS 连接表（`FrontendMessageWebSocketHandler`，连接本身属于本实例，跨实例推送已支持）、组件状态（`target/test-components-state.json` / `ComponentStateStore`）、部分缓存与插件状态。
- 影响：重启会断开 WS 连接并丢本地状态；无法水平扩展**入站连接**；Redis 故障期间前端广播回退 RabbitMQ 单共享队列（其他实例可能收不到），官方多实例可能重复 seq 触发 40054005。
- 缓解：继续用 Redis/DB 承载会话与计数；组件状态入库。

### 8. 官方网关 session resume（已实现，受官方 5 分钟窗口限制）
- 现状：保存 `session_id + lastSeq`，HELLO 后优先 op=6 Resume，6 秒无响应回退 Identify；op=9 清空 session。
- 剩余风险：官方 session 有效期有限，长时间断线仍会丢事件；Resume 失败回退期间的消息无法补。

## 三、可靠性与成本（P1）

### 9. 官方通道单点
- 单 active 机器人、单 WebSocket；`OfficialReplySequencer` 进程内。
- 影响：网关掉线期间收不到任何群消息；多实例需改计数存储。

### 10. AstrBot 是默认 AI 通道（已加 OpenAI 兼容兜底，默认关闭）
- 现状（2026-12-08）：`ChatProvider` 抽象之上加了装饰器 `FallbackChatProvider`（`@Primary`）+ 兜底实现 `OpenAiCompatChatProvider`。AstrBot **连不上/超时/5xx**，或返回 200 但正文是上游错误（`LLM 响应错误`、`All chat models failed`、`AuthenticationError`、`Insufficient Balance`、`Token is invalid`、`未找到指定的提供商`，可配 `ai.fallback.error-markers`）时，自动改打 `{ai.fallback.base-url}/chat/completions`。4xx（模型不在配置、参数错）**不兜底**，避免把配置问题伪装成可用。
- 边界：兜底**没有**会话记忆、人格档案、视觉能力与工具循环；带图请求直接报 `AI_FALLBACK_TEXT_ONLY`。摘要/分析的「一次性会话 + 标题回写」仍依赖 AstrBot，兜底模式下不会产生 AstrBot 会话。
- 默认 `ai.fallback.enabled=false`：没配 key 的部署不会悄悄换模型；关闭时行为与之前完全一致（AstrBot 的错误文本原样返回给用户）。
- 复验：把 `astrbot.api-url` 指向 `127.0.0.1:1`（连接拒绝）→ 兜底应答；AstrBot 在线但供应商 402 → 同样兜底；同一请求在兜底关闭的实例上仍显示 AstrBot 原始错误。测试 `FallbackChatProviderTest`(10) + `OpenAiCompatChatProviderTest`(6)，其中一条用 JDK `HttpServer` 起本地 OpenAI 兼容端点跑通整条链。
- 剩余风险：兜底模型与主模型答案质量/价格不同，用户只会在回复里看到内容变化（日志有 `兜底模型已应答 … tokens=`）；多个实例各自计数，没有全局「AstrBot 熔断」；兜底不参与积分计价（当前 `cost=0`，因为拿不到 AstrBot 的 token 计价口径，需按实际情况补）。

### 11. TTS 单端点内串行、按端点池并发（2026-12-17 复核）
- 位置：`service/GptSovitsService.java` 的 `TtsEndpoint` / `endpointFor` / `awaitEndpoint` 相关实现与 `service/TtsEndpointPoolTest.java`。
- 现状：`gpt-sovits.api-urls` 可配置多个独立 GPT-SoVITS 端点，角色按配置顺序轮转固定分配到端点，每个端点各自持有 `ReentrantLock`，排队争取锁带超时，避免单个朗读高峰无限堆积。单端点部署或全部 URL 指向同一进程时仍是全局串行。
- 原因：GPT-SoVITS 的 `/set_gpt_weights`、`/set_sovits_weights` 是**单进程全局状态**，切换权重与合成必须成组互斥；因此不能把同一端点简单改成按角色分锁，并发收益来自真正独立的多个端点而非缩小锁粒度。

### 12. 长驻进程靠人工托管（**已补看门狗自愈，2026-12-13**）
- 现状：`qqai-launcher/start-qqai.ps1` 一键起前后端并自动巡检；`check-qqai.ps1` 只读体检（有 FAIL 退出码 1）。
  2026-12-13 起另有 `watchdog-qqai.ps1` + 计划任务 `qqai-watchdog`（登录时 + 每 5 分钟）：
  后端按 `/api/system/health` 判活、不健康先杀端口占用再拉最新 jar；前端不在则 `npm run dev`；
  AstrBot 不在则 `astrbot.exe run`（cwd=`%USERPROFILE%`）。日志 `logs\watchdog.log`（JSON，>2MB 截断）。
  实测三进程全杀后 50s 全部恢复。
- 剩余风险：看门狗只保证**进程活着**；重启的是 `backend\target` 最新 jar（改代码后要先 `mvn package`）；
  前端仍是 Vite dev server；业务正确性（登录/分页/权限）仍靠巡检。
- 缓解：要长期对外服务时把前端换成静态托管（`npm run build` + Nginx/Caddy），看门狗里换宿主即可。

### 13. 可观测性偏弱（**已补指标与 trace，2026-12-13**）
- 现状：`actuator health/info/metrics` + `/actuator/prometheus`（Micrometer，`application="qq-ai-assistant"` 标签）；
  每个请求带 `traceId`（响应头 `X-Trace-Id`，支持客户端透传，脏值丢弃），日志 pattern 含 `[%X{traceId:-}]`，
  可从用户截图里的 traceId 直接定位 application.log 对应行。
  `/actuator/prometheus` 允许本机回环免 token（`hasIpAddress('127.0.0.1')`），其它来源仍需 ADMIN。
- 业务指标（2026-12-13 补）：`qqai.inbound` / `qqai.ai.chat` / `qqai.reply.send` 三条 Timer+Counter（tag：result、provider/channel），后台「组件控制」页顶部有「运行指标（进程启动以来）」卡，`GET /api/admin/metrics/summary` 返回成功率/平均/峰值。
- TTS（2026-12-13 补）：`qqai.tts.queue`（result=ok/timeout）与 `qqai.tts.synthesize`（result=ok/error），后台卡片第 4 列显示合成成功率与排队超时数。
- 剩余：无告警规则、无 Grafana 面板。
- 缓解：下一步用 Micrometer `Counter/Timer` 埋「收消息→入库→AI→回复」四段，并给 Prometheus 配告警。

## 四、官方通道能力缺口（P1）

### 14. 官方群出站图片/文件已接线，真实官方群联调待补
- 位置：`adapter/im/OfficialImAdapter.java` 接入 `OfficialBotGateway.uploadGroupMedia/sendGroupMedia`；图片段（base64/本地路径）与 `uploadGroupFile` 均已实现，渠道上限 5MB，网页能力位 `maxUploadMb` 随 `ImChannelService` 下发（OneBot 20MB / 官方 5MB）。
- 现状：官方出站服务、适配器、网关准入（mock HttpClient）与前端只读浏览器夹具已验证；本机没有线上官方凭据/白名单，真实群发送与线上错误码映射未做实机回归。
- 剩余限制：官方不支持图文同条，适配器会先发媒体再另发文本，文本失败不回滚已发媒体（返回可读错误）；文件上传当前为主动发送（不携带引用）；NapCat/SnowLuma 的文件上传接口本身也不带引用。

### 15. 群名依赖「旧名替换」启发式
- 官方接口不会因机器人改名而更新群名；当前用 `previous_bot_name` 做子串替换。
- 风险：若群名里的旧名不是机器人名，会被误替换（概率低，仅限该机器人所在官方群）。

### 16. 被动回复窗口/主动频控已本地建模，仍以官方返回为准
- 位置：`im/official/OfficialMessagingPolicy.java`、`OfficialBotGateway.java`、`OfficialImAdapter.java`。
- 现状：默认群聊被动窗口 60 分钟（收到群事件记录首次接收时间，重复事件不续期；重启后回查 `messages.serverRecvMs`/`sendTime`，未知时间拒绝）；`OfficialReplySequencer` 仍限制同一源消息最多 5 次。主动消息（无 `msg_id`）在发送前按 Bot 30 条/分、单群 20 条/分、单群 1000 条/上海自然日做本地滑窗预留，超限不发 HTTP；可用 `official.messaging.*` 环境变量覆盖。`OfficialTtsService` 会在 GPT-SoVITS 合成、群媒体复制与上传前先校验回复归属、被动窗口或主动配额，命中直接抛可读业务错误（控制器退还预扣积分），避免无谓合成/上传；真正发送时网关仍原子复核。
- 剩余限制：本地策略是保守提前判定，多实例实例间不共享主动配额，最终仍以官方返回码为准；本地超限返回可读失败，不代表官方额度已恢复。主动消息没有自动降级为被动（窗口过期直接拒发并提示等待成员重新发言）。

## 五、工程质量（P2）

### 17. 测试结构偏「单元/切片」
- 后端 **691 项全绿**（690 通过 + 1 项可选真实 Redis 集成测试默认跳过，2026-12-16）；官方网关仍无真实集成测试（依赖真实凭证 + IP 白名单），由 mock 官方 HTTP/WS 的契约测试与 `OfficialBotGatewayPolicyTest` 覆盖本地准入。
- 前端 `npm run guard` 为静态守卫；另有 `frontend/scripts/` 下 Playwright 脚本覆盖登录/暗色体检/支付链路/安全加固/找回密码/外观设置等关键路径（需显式指定 JWT 与 CHROME_PATH 运行）。
- 媒体下载已补测试隔离回归（`RabbitMQConfigListenerTest` 防止测试监听器抢占共享 RabbitMQ）与补偿单测（`MediaPendingRecoveryServiceTest`）。

### 18. 文档与代码漂移
- `doc/CODE_WIKI.md` 原本没有官方通道章节（本次补）；`doc/DEFENSE_GUIDE.md` 仍以 NapCat 为主线（本次加现状说明）。
- 缓解：文档随批次更新，关键类名/接口写进文档并由 `npm run guard` 类脚本校验。

### 19. 前端大组件
- 原 `ChatInterface.vue` 约 3600 行（script 约 1800 行）；本轮已拆为 5 个职责 composable：`useChatMessages`（分页/WS/滚动/未读/摘要）、`useChatDigest`（日报/导出/推送）、`useChatSearch`（标签搜索/跳转）、`useChatComposer`（输入/回复/@/附件/拖放/TTS/表情/戳）、`useChatSelection`（多选/转发/删除/分析请求）。主组件 script 约 80 行，保留 template/style，并新增 `frontend/scripts/check-chat-composables.mjs` 纳入 `npm run guard` 防回退。
- 剩余：拆分为纯 ref 参数协作，未额外引入 Vitest；通过 Playwright 只读夹具回归输入、发送、日报、标签搜索与附件上限。

### 20. 归档与保留策略存在但需按部署确认
- `MessageArchiveService`（每天 2:00 逻辑归档 90 天前，只改可见性，标完 `archived=true` 后**当场接力**物理冷备）、`MessageColdArchiveService`（默认关闭，只搬 `archived=1` 且超保留期的行）、`MediaRetentionScheduler`（每天 4:00）、订阅过期任务（2:00）均已实现。两段是**一条链**：`archived=1` 是下架的唯一入口，冷表只做物理瘦身，不再有独立的冷备 cron，也不会删任何消息（旧的「归档 N 天后真删」任务已移除）。
- 风险：默认 cron 在生产是否需要调整、归档后查询是否覆盖历史，需在部署文档中明确。

## 六、答辩时的建议讲法

1. **主动承认边界**：单实例、无多租户、密钥未加密——这是「课程/毕业设计规模」与「生产级」的差距，不是没意识到。
2. **给出演进路径**：Redis 化状态 → Flyway 迁移 → 密钥加密 → 官方 resume → 多实例。
3. **强调已解决的难点**：官方协议适配（openid/引用/转发/TTS 两步上传/msg_seq）、媒体 ACL、计费归属可证、消息去重维度修正。
4. **用证据说话**：581 项测试、真实群联调日志、DB 回填结果、Playwright 截图。

## 七、外部供应商地址约定（2026-12-08 补）

- **OpenCode 有两个互不相通的端点**：`https://opencode.ai/inference/openai/v1` 是 Console（按量付费、扣余额），
  `https://opencode.ai/inference/go/v1` 才是 Go 订阅（$10/月）；把 Go 的 key 发到 Console 端点会拿到
  `402 ... billed from your balance, not your Go subscription`。面板已内置「常见供应商」预设，
  选 OpenCode Go 会直接填对地址，并在备注里写清两者差别。
- Go 端点还强制要求请求带稳定会话头，否则 `400 Request is missing x-opencode-session`。
  后端在 Base URL 命中 `opencode.ai/inference/go` 时自动给 provider-source 补
  `custom_headers: {x-opencode-session: qqai-astrbot, User-Agent: qqai-astrbot/1.0}`（用户自配的同名字段不覆盖）。
- Base URL 校验放行**本机回环**（Ollama / LM Studio / vLLM 常见用法，AstrBot 就在本机）；
  内网段、链路本地（含 169.254.169.254）与非 http(s) 仍然拒绝。

- **模态声明**：AstrBot 按 `modalities` 决定谁能接图；缺省等于「只能文本」，带图会回退到别家
  （本会话就因此回退到 key 失效的 deepseek → `401 Token is invalid`）。`injectProvider` 新建模型默认写
  `modalities: [text, tool_use]`；多模态模型（如 `gemini-4-argon`）需手动补 `image/audio`。
- **失效 key 的来源要禁用**：`deepseek` 的 key 报 401 后仍会参与回退，最省事的做法是先 `enable=false`，
  换到有效 key 再打开，否则「文字正常、发图 401」这种间歇性故障很难定位。

## 八、积分制与自带 Key（BYOK）的边界（2026-12-08 补）

两套计费并存时的**唯一规则**：看模型 ID 的 `<providerSource>` 前缀是不是这个用户在
「AstrBot 设置 → 提供商」里填过**完整 Key** 的来源。

| 场景 | 计费 |
|---|---|
| 模型属于用户自己填了 Key 的来源（如 `opencodego/xxx`） | **不扣积分**，不校验余额/配额，响应 `billing="byok"` |
| 平台来源（管理员在后台配的来源、或用户只填了掩码） | 按原积分规则扣费，响应 `billing="platform"` |
| 模型是 `default`（由配置档案决定） | 归属不明，按平台计费 |

- 开关：`credits.byok.free=false` 可整体关掉 BYOK 免费，回到纯积分制。
- 前端提示：BYOK 时显示「自带 Key · 本次不扣积分（剩余 N）」，不再出现「本次消耗 0 积分」这种误导文案。
- 判定实现：`ByokService.isByok(userId, model)`（来源名归一化与 `AstrBotAdminConfigService.normalizeSourceId` 同口径）。
- **已知限制**：`/analyze`、`/analyze-selected` 不携带模型信息，仍按平台计费；
  AstrBot 的 provider-source 是**全局**的（单机单租户），多用户场景需要给来源加用户前缀，否则 A 建的来源 B 选了会按平台计费。

## 九、运行保障：看门狗与自愈边界（2026-12-13 补）

- 巡检（`check-qqai.ps1`）与自愈（`watchdog-qqai.ps1`）分离：前者只读、有 FAIL 退出码 1；后者只负责「活着/拉起」，
  由 Windows 计划任务 `qqai-watchdog` 每 5 分钟跑一次（`install-watchdog.ps1` 注册，`-Uninstall` 卸载）。
- 后端健康判定不是「端口通」而是 `/api/system/health` 的 `data.status=ok`；否则会把正在初始化或假死的进程当成健康。
- 计划任务不能直接跑 `pwsh.exe`：Task Scheduler 会先建控制台，`-WindowStyle Hidden` 来不及生效，表现就是每 5 分钟闪一下黑框。现改为 `wscript.exe` 跑 `run-hidden.vbs`（GUI 子系统 + `Run(cmd,0)`），全程无窗口。
- 自愈重启的是 `backend\target` 里**最新 jar**：改完代码要先 `mvn package`，否则看门狗拉起来的还是旧版本（这是刻意取舍，
  避免计划任务里跑 Maven 编译）。
- AstrBot 自愈依赖 `astrbot.exe run` + 正确根目录（含 `.astrbot` 与 `data`）。本项目根是**仓库同级 `Astrbot\`**；若误用 `%USERPROFILE%` 会起出第二个实例（另一套配置/API key，后端一律 401）。
- 前端自愈是 `npm run dev`（Vite 开发服务器），适合本项目当前「本机自用」形态；真要长期对外服务应改成
  `npm run build` + 静态托管，看门狗里换成对应宿主即可。
- 局限：看门狗只保证进程活着，不保证业务正确（登录链路/分页/权限仍靠 `check-qqai.ps1` 的人工或 CI 巡检）。
