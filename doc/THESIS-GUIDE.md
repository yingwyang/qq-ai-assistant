# 答辩与技术细节阅读指南

> 目标：让你在 2 周内能从「跑起来」走到「讲得清、答得上」。
> 配套：`doc/CODE_WIKI.md`（模块细节）、`doc/LIMITATIONS.md`（已知短板）、`doc/IM-CHANNEL.md`（IM 通道）、`doc/DEFENSE_GUIDE.md`（答辩稿）。

## 1. 一句话定位

QQ 群智能管理平台：**消息接入 → 统一入库 → AI 对话/摘要 → 语音合成 → 实时网页 → 积分订阅 → 管理后台**。
技术栈：Spring Boot 3.2 / Java 21 / MySQL / RabbitMQ / Vue 3 + Vite；AI 走 AstrBot；TTS 走 GPT-SoVITS；IM 支持 NapCat / SnowLuma / QQ 官方机器人。

## 2. 目录地图

```text
backend/src/main/java/com/qqai/
├─ controller/      28 个 REST 控制器（消息、群、AstrBot、积分、管理后台、官方 TTS…）
├─ service/         48 个业务服务（MessageService、GptSovitsService、OfficialBindingService…）
├─ repository/      JPA 仓储（MessageRepository、GroupRepository…）
├─ entity/          Message、Group、User、UserQqBinding、OfficialGroupBinding、Credit…
├─ im/official/     官方机器人通道（Gateway / Ingest / Normalizer / Reply / TTS / Sequencer）
├─ adapter/im/      ImGateway 实现：NapCat、Official、Routing（按渠道分发）
├─ adapter/chat/    ChatProvider 实现：AstrBotChatAdapter
├─ adapter/tts/     TtsProvider 实现：GptSovitsTtsAdapter
├─ capability/      能力接口（ImGateway / ChatProvider / TtsProvider）
├─ consumer/        RabbitMQ 消费者（媒体下载、语音转码、广播）
├─ websocket/       前端消息推送（订阅 + 广播）
├─ component/       本机组件编排（AstrBot/GSV/NapCat 启停、健康检查）
├─ config/          Security、MediaAccessFilter、CORS、RabbitMQ…
└─ scheduler/       定时任务（归档、订阅过期、媒体保留）

frontend/src/
├─ views/           HomeView（三栏）、AdminView、UserCenter、DocView
├─ components/      ChatInterface、Sidebar、MessageContent、AstrBotChat、UserOfficialBotPanel…
├─ composables/     useMessageWebSocket、useResponsive、useTheme…
└─ services/api.js  统一请求封装（同源 Cookie）
```

规模：后端 254 个 Java 文件 / 约 4.1 万行；前端 45 个 Vue + 35 个 JS；后端测试 581 项。

## 3. 架构（自上而下）

```text
QQ 客户端
  ├─ NapCat/SnowLuma（OneBot 11）──webhook──┐
  └─ QQ 官方机器人（WebSocket 事件）───────┤
                                          ▼
                             ImGateway（Routing 按渠道）
                                          ▼
                        MessageParser/Normalizer → MessageService
                                          ▼
                     MySQL(messages/chat_groups) + Redis(限流/黑名单/广播) + RabbitMQ(媒体/分析/广播回退)
                                          ▼
        ┌─────────────── 前端 WebSocket 广播 ───────────────┐
        ▼                                                  ▼
   Vue 群聊界面（实时消息/引用/转发/语音/未读）       AI 链路（ChatProvider → AstrBot）
                                                          ▼
                                             摘要 / 日报 / 分析 / TTS
```

关键设计：
- **messages 是唯一事实源**：所有渠道、所有展示都从它读；出站回复也要落库（官方 Bot 不会回传）。
- **能力接口 + 适配器**：`ImGateway`/`ChatProvider`/`TtsProvider` 三个接口把「渠道/模型/语音」与业务解耦，加渠道不改业务。
- **权限两条线**：QQ 号绑定（`UserQqBinding` + `group.owner_qq`）与官方 openid 绑定（`official_group_bindings`）分开，互不复用。
- **计费可证**：每次模型调用带 `selected_provider/selected_model`，计费写流水；禁止静默回退。

## 4. 六条关键流程（答辩必讲）

### 4.1 入站消息
`NapCatWebSocketHandler` / `OfficialBotGateway` → `MessageParserService`（NapCat CQ 码）或 `OfficialMessageNormalizer`（官方字段）→ `MessageService.saveMessage`（按 `(groupId,messageId)` 幂等）→ 媒体任务入 RabbitMQ → 广播 `new_message`。

### 4.2 AI 对话
`AstrBotController` → 积分预检 → `AstrBotChatAdapter` 组装请求（`session_id=qqai-<conversationId>@人格`、`selected_provider/model`）→ POST `/api/v1/chat` 读 SSE → 落库对话 + 扣费。

### 4.3 摘要 / 日报
批量摘要走 RabbitMQ 逐条处理；一次性 session（`qqai-<uuid>`）用完即删；用户触发的分析会话保留 30 天并补标题；日报按天聚合，可推送到群。

### 4.4 TTS
前端 `/api/system/tts` → `CreditService.spendForTts` 预扣 → `GptSovitsService`（`ttsLock` 串行、按内容寻址缓存）→ 失败 `refundForTts` 精确退费。

### 4.5 官方群被动回复
事件 `d.id` 作为 `msg_id`；`OfficialReplySequencer` 分配 `msg_seq`（1..5，文本/语音共用）→ `POST /v2/groups/{openid}/messages` → 成功后写回 `messages`（`self_qq=official`）并广播。

### 4.6 官方 TTS（两步上传）
生成 wav → 复制到 `/images/voice/<openid>/`（走群 ACL）→ `POST /v2/groups/{openid}/files`（`file_type=3`，Base64）拿 `file_info` → `msg_type=7` + `media.file_info` 发送 → 落库 `VOICE`。

## 5. 数据模型（核心表）

| 表 | 作用 | 关键约束 |
|---|---|---|
| `messages` | 消息事实源 | `uk_group_msgid(group_id, message_id)`；`self_qq='official'` 区分官方 |
| `chat_groups` | 群档案 | `uk_group_owner(group_id, owner_qq)` |
| `users` | 账号/角色 | `ADMIN/USER`、`token_version` |
| `user_qq_bindings` | QQ 号绑定 | `uk_user_qq(user_id, qq_number)` |
| `official_group_bindings` | 官方 openid 绑定 | `(group_openid, member_openid)` |
| `user_official_bots` | 每用户官方配置 | 单 `active`；`previous_bot_name` 支持改名 |
| `credit_transactions` | 积分流水 | `related_id` 支持退费幂等 |
| `group_read_state` | 已读位置 | 未读计数来源 |

## 6. 设计取舍（老师最常追问）

1. **为什么用 AstrBot 而不是直接调模型？** 统一多 provider、人格、会话记忆、SSE；代价是多一个单点（见 LIMITATIONS #10）。
2. **为什么单实例？** 课程/毕业设计规模，部署简单；代价是内存态无法水平扩展（#7）。
3. **为什么 messages 要存机器人回复？** NapCat 会回传自己发的消息，官方 Bot 不会；统一落库才能保证两端一致。
4. **为什么官方 openid 要单独绑定？** 官方不提供 QQ 号，复用 QQ 号 ACL 会导致普通成员永远看不到群（已踩坑）。
5. **消息唯一性为什么按群？** QQ `message_id` 只在群内唯一，跨群重复；全局唯一会丢消息（已修）。
6. **为什么 TTS 要预扣+退费？** 合成失败不能白扣；用 `requestKey` 精确退费，幂等。

## 7. 两周阅读计划

**第 1 周：跑通 + 主链路**
- D1：`README` + 启动前后端 + 登录后台，对照 `doc/DIAGRAMS.md` 的图 1/图 2 画一张自己的架构图。
- D2：`MessageService` / `MessageRepository` / `Message` 实体，理解分页、未读、去重。
- D3：`NapCatWebSocketHandler` → `MessageParserService` → `MessageService`，跟一条消息走完。
- D4：`AstrBotChatAdapter` + `AstrBotController`，跟一次 AI 对话（含 session/计费）。
- D5：`GptSovitsService` + `CreditService`，跟一次 TTS（预扣/缓存/退费）。

**第 2 周：官方通道 + 权限 + 答辩**
- D6：`OfficialBotGateway`（token/gateway/WS/READY/心跳/重连）。
- D7：`OfficialMessageNormalizer` + `OfficialMessageIngestService`（文本/@/引用/转发/附件）。
- D8：`OfficialReplyService` + `OfficialReplySequencer` + `OfficialTtsService`（msg_id/msg_seq/两步上传）。
- D9：`SecurityHelper` / `MediaAccessFilter` / `FrontendMessageWebSocketHandler`（两条 ACL + 实时推送）。
- D10：`doc/LIMITATIONS.md` 逐条自问自答，准备答辩。

## 7.1 图集

架构图、DFD（Level 0/1）、入站/出站/官方时序、官方网关与组件状态机、核心 ER 图都在 [DIAGRAMS.md](DIAGRAMS.md)；讲解顺序见该文件末尾「使用建议」。

## 8. 可演示清单（现场 5 分钟）

1. 网页实时收消息（不刷新）+ 未读红点。
2. 引用/合并转发/图片正常渲染。
2.1 渠道能力：切到 SnowLuma 发一条消息 → 撤回 → 网页气泡变「已被撤回」；多选 2 条 → 「合并转发」→ QQ 收到聊天记录。
2.2 互动：悬停气泡「表情」贴 👍、点 badge 取消；「戳一戳」对某个成员执行一次。
2.3 私聊：用另一个 QQ 给机器人发消息 → 侧边栏出现私聊会话 → 回文本 / 发文件。
3. 官方群 `@机器人` → AI 回复（网页与 QQ 同步）。
4. 官方群语音：输入文本 → 点语音按钮 → QQ 收到语音、网页出现 VOICE 消息。
5. 后台：积分流水、审计日志、AstrBot 配置、IM 渠道切换。
6. 测试：`mvn -o -B -ntp -Dtest=OfficialMessageNormalizerTest test` 现场跑一个。

## 9. 常见提问与回答要点

- **Q：消息重复怎么办？** 按 `(groupId, messageId)` 幂等 + 数据库复合唯一 + 冲突按重复处理。
- **Q：怎么保证 AI 计费不出错？** 请求显式下发 provider/model，流水记录；失败按 `requestKey` 退费；下游 provider_stats 可核对。
- **Q：媒体安全怎么做的？** `/images/<type>/<groupId>/` 走群 ACL，`/uploads/tts/<owner>/` 仅本人；路径穿越拦截；下载做 SSRF 校验（含重定向逐跳）。
- **Q：官方通道和 NapCat 有什么本质区别？** 协议、身份（openid vs QQ 号）、事件形态、出站是否需要落库、被动回复窗口。
- **Q：性能上做过什么优化？** 深分页改 keyset（O(offset)→O(log N)，实测 0.19s→0.015s）、WS 广播改群倒排（O(全部会话)→O(群订阅数)）、搜索加 30 天时间窗；并说明「复合索引不必要」的 EXPLAIN 证据（见 `doc/PERFORMANCE.md`）。
- **Q：同一功能怎么兼容三个渠道？** `Capabilities` 15 位能力位 + `ImGateway` 契约：业务只调网关，差异收敛在三个适配器；能力位为 false 时前端隐藏入口（如官方渠道的附件/表情/戳一戳），并标出实测结论（见 `doc/CHANNEL-PARITY.md`）。
- **Q：项目最大的不足？** 直接引用 LIMITATIONS 的 P0：密钥明文、内存态、无迁移脚本、官方无 resume；并给出演进顺序。

## 10. 关键类索引

| 主题 | 入口 |
|---|---|
| 消息入库/查询 | `service/MessageService`、`repository/MessageRepository` |
| NapCat 入站 | `websocket/NapCatWebSocketHandler`、`service/MessageParserService` |
| 官方入站 | `im/official/OfficialBotGateway`、`OfficialMessageIngestService`、`OfficialMessageNormalizer` |
| 官方出站 | `OfficialReplyService`、`OfficialReplySequencer`、`OfficialTtsService` |
| 渠道路由 | `adapter/im/RoutingImGateway`、`adapter/im/OfficialImAdapter` |
| AI | `adapter/chat/AstrBotChatAdapter`、`controller/AstrBotController` |
| TTS | `service/GptSovitsService`、`adapter/tts/GptSovitsTtsAdapter` |
| 权限 | `common/SecurityHelper`、`config/MediaAccessFilter`、`security/*` |
| 实时推送 | `websocket/FrontendMessageWebSocketHandler`、`consumer/BroadcastConsumer` |
| 组件编排 | `component/ComponentOrchestrator`、`ComponentHealthScheduler` |
