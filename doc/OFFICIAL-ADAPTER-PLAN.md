# QQ 官方机器人对接收尾计划

> 基线：2026-11-24，当前提交 `4b012ed`
> 状态：P0–P3 已完成；2026-11-23/24 完成两轮缺陷修复（见第 6 节），后端全量 **402 项**全绿；官方群名与机器人昵称已跟随平台改名。
> 范围：只改官方通道，不回退/不重写 NapCat、SnowLuma、现有网页聊天。

## 1. 现状

已验证：

- 官方 WebSocket READY、心跳、断线重连
- 两个官方群消息接收、入群、群名
- 文本、@、纯 @、图片、引用、表情、结构化/扁平合并转发
- @ 触发 AstrBot、官方被动回复（msg_id + msg_seq）
- 机器人回复写入 messages，网页可见
- openid 绑定、普通用户群 ACL、owner 自动可见
- 前端 WebSocket 订阅、`/since` 官方增量查询
- 官方回复入库后网页实时显示

尚未完成：

1. 官方 TTS 音频发送
2. 未选中官方群的小红点（当前 WebSocket 只订阅当前群）
3. 入站语音/文件的完整下载与播放验证
4. 官方消息归一化的进一步抽象（减少以后逐字段修补）

## 2. 已完成（2026-11-22）

- 引用递归解析、messageType=REPLY、引用表情归一化
- WebSocket 官方绑定订阅、/since 官方增量查询
- 侧边栏全局订阅（subscribe_all）触发群列表/未读刷新
- 官方 TTS：GPT-SoVITS → /v2/groups/{openid}/files → msg_type=7
- TTS API：POST /api/groups/{groupId}/send-tts
- 实测 TTS 返回 sent=true，messages 写入 VOICE 自消息

## 3. 目标

- 官方群与 NapCat 在 **文本 / @ / 图片 / 引用 / 合并转发 / 语音 / TTS** 上行为一致
- 官方出站与入站都不依赖手工刷新
- 所有新增能力都有：单元测试、接口/日志证据、真实群验证

## 3. 批次与交付

### P0 收尾验收（先做）

**P0.1 引用与实时回归**

- 发一条引用普通文本、引用图片、引用表情
- 断言：
  - `messageType=REPLY`
  - `replyToNickname/replyToContent` 有值
  - 前端引用框出现
- 页面保持打开发消息，断言 WebSocket 实时追加、无需刷新
- 修正旧数据不保证回溯，只验证新消息

**P0.2 未读红点**

- 后端：增加 `subscribe_all`（或 Sidebar 独立全局订阅）
- 授权范围：当前用户 QQ 绑定群 + 官方 openid 绑定群
- 前端：Sidebar 接收 `new_message` 后按 groupId 增未读数；当前选中群不增加
- 验收：
  - 当前群实时显示
  - 另一个官方群收到消息时侧边栏红点 +1
  - 点开后红点清零

**P0.3 回归测试**

- `OfficialMessageIngestServiceTest`
- 新增官方事件 fixture：text / @ / quote / forward / image / voice
- `npm run build`、`npm run guard`
- 后端全量测试

### P1 官方 TTS 发送（已完成基础版）

**后端**

1. `OfficialBotGateway` 增加：
   - `uploadGroupMedia(groupOpenid, fileType, fileName, byte[] data)`
     - `POST /v2/groups/{group_openid}/files`
     - `file_type=3`（语音）
     - `file_data` 用 Base64
     - `srv_send_msg=false`
     - 解析 `file_info` / `ttl`
   - `sendGroupMedia(groupOpenid, fileInfo, replyMessageId, msgSeq)`
     - `msg_type=7`
     - `media: { file_info }`
     - 有 replyMessageId 时带 `msg_id + msg_seq`

2. 新增 `OfficialTtsService`：
   - 调用 `GptSovitsService.generateVoice(text, userId, character)`
   - 从 `/uploads/tts/...` 读取本地文件
   - 上传为语音，发送到官方群
   - 成功后写入 messages：
     - `messageType=VOICE` 或 `AUDIO`
     - `selfMessage=true`
     - `selfQq=official`
     - `content=/uploads/tts/...`
   - 失败不扣费、不写假消息

3. API：
   - `POST /api/groups/{groupId}/send-tts`
   - body：`text`、`character`、可选 `replyToId`
   - 复用群访问校验、发送限流、积分/审计
   - 官方群通过 `OfficialBindingService` 授权

**验收**

- 官方群收到语音条
- 网页出现机器人语音消息
- 超过 5MB 走分片或明确报错，不静默截断
- 失败日志包含官方 err_code

### P2 入站语音/文件

- 官方 `attachments` 全部遍历，不只取第一条
- voice：优先 `voice_wav_url`，下载到本地并播放
- file：保留文件名/大小/URL，下载失败给可读占位
- 图片多附件：按多条消息或附件数组落库（先定义契约，避免破坏前端）
- 死链/过期 URL：回退官方原 URL，不丢消息

### P3 归一化重构（降低后续成本）

新增 `OfficialMessageNormalizer`：

输入官方 `d`，输出内部结构：

```text
NormalizedInbound {
  text, mentions, replyTo, forwardMessages, attachments,
  replyToAt, messageType
}
```

职责：

- `content` / `msg_elements` / `attachments` / `mentions` 统一
- `faceType` → CQ 表情
- `102/103/101` 分流
- 机器人自己的 mention 保留显示名，AI 输入前再剥离

`OfficialMessageIngestService` 只负责：

```text
normalize → dedupe → save → group upsert → optional reply
```

以后新字段只改 normalizer，不再改业务层。

## 4. 风险与边界

- 官方主动消息有频控；TTS 优先走被动回复 `msg_id`
- 群主未开启「接收所有消息」时只能收 @，代码不能补历史
- 官方不提供 QQ 号，openid 绑定必须独立于 QQ 绑定
- 官方富媒体可能只下发扁平摘要；不能伪造不存在的记录
- 单 active 官方 gateway 仍是当前部署约束；多用户多 bot 不在本计划

## 6. 2026-11-23 缺陷修复批次

**数据完整性**
- `messages.message_id` 由全局唯一改为 `uk_group_msgid(group_id, message_id)` 复合唯一；`saveMessage` 预检 + 唯一约束冲突按重复幂等处理（`8375adf`）。
- 引用解析改用 `findByGroupIdAndMessageId`，避免跨群重复 ID 导致多行查询抛异常（`8375adf`）。
- 官方入站：部分附件下载失败保留远端 URL；带附件的引用不再降级成 REPLY；昵称缺失显示「群成员」；官方回复 ID 加随机后缀避免同源二次回复被去重（`4de1552`）。

**官方 TTS**
- 新增 `OfficialReplySequencer`：同一 source message 的被动回复 seq 递增（1→5），文本与语音共用，超限 429（`4e3f8b8`）。
- `replyToId` 必须属于当前群，否则 400；上传路径校验 `startsWith(uploadBaseDir)`（`4e3f8b8`）。
- 语音副本落到 `/images/voice/<group_openid>/<date>/`，群成员可播放；`MediaAccessFilter` 识别 32 位官方群 ID（`4e3f8b8`）。
- 接口加限流（`group-send:<userId>` 10/分）、积分预扣与失败退费、`OFFICIAL_TTS_SEND` 审计；错误只回可读文案（`4e3f8b8`）。

**实时与未读**
- 官方群前端身份用 `official`，WS 实时消息不再被过滤（`648c96d`）。
- 官方群未读走 `recentGroupStats`，侧边栏红点可显示（`648c96d`）。
- 侧边栏按后端 `official` 标记分组（`648c96d`）。
- WS 广播加空会话保护与授权群缓存，避免 NPE 与逐条查库（`648c96d`）。

**网页发送/回复**
- `OfficialImAdapter` 支持 `reply` 段：转成官方被动消息（`msg_id` + 递增 `msg_seq`），网页回复不再报「不支持消息段」（`31ed82a`）。
- 群发失败文案按渠道区分：官方通道不再提示「NapCat 未登录」（`59e546f`）。
- `OfficialTtsController` 非法 `replyToId` 记录日志，不再静默吞异常（`45da161`）。

**回归基线**
- 全量 `mvn test`：402 项（2026-11-23，较 377 基线新增 25 项）；首轮仅 `ErrorLeakGuardTest` 命中静默 catch，修复后该用例 4/4 通过。

**已知环境阻塞**
- 2026-11-23 本机公网出口变为 `182.106.117.56`，官方 gateway 返回 11298/40023002「接口访问源IP不在白名单」，需在 QQ 开放平台重新加白后才能做官方群真机回归。

## 5. 完成标准

- 官方两个测试群全部通过：文本、@、图片、引用、转发、语音、TTS
- 页面无需刷新即可看到新消息和未读红点
- 后端全量测试绿 + 前端 build/guard 绿
- 文档 `doc/IM-CHANNEL.md` 同步能力边界

## 7. 2026-12-16 增补：网页出站媒体与本地消息策略

- **官方群出站图片/文件已接线**：`OfficialBotGateway.uploadGroupMedia/sendGroupMedia` 已存在，本轮由 `OfficialImAdapter` 接入 `image` 段（`data.file` 支持 `base64://` 与本地路径，带 `name`）及 `uploadGroupFile`（普通文件，≤5MB）。媒体经 `POST /v2/groups/{openid}/files` 上传（图片 `file_type=1`、文件 `file_type=4`）后以 `msg_type=7` 发送；带 reply 时图片消息带 `msg_id/msg_seq`，官方不支持图文同条，因此附加文本再单独发一条（`sequencer.next` 再取号）。`ImChannelService.Capabilities` 新增 `maxUploadMb`（NapCat/SnowLuma 20、官方 5），`OutboundMediaService` 在通用 20MB 校验后再按渠道上限拦截，并透出适配器失败原因。
- **被动/主动策略已本地建模**：新增 `OfficialMessagingPolicy`（`official.messaging.*`，默认 `passive-window-minutes=60`、`active-bot-per-minute=30`、`active-group-per-minute=20`、`active-group-per-day=1000`）。`OfficialBotGateway.handlePayload` 记录首次群事件接收时间（`merge` 保留最早），重启后被动校验可回查 `MessageService.findByGroupIdAndMessageId` 的 `serverRecvMs`/`sendTime`；未知时间拒绝。所有文本/媒体发送前经 `admitMessage`：有 `msg_id` 校验窗口，无 `msg_id` 以滑动窗口占用主动配额，拒绝时不发 HTTP；`OfficialImAdapter` 预检提前返回可读原因，网页接口 503 透出以「官方」开头的策略原因。
- **验证边界**：`OfficialImAdapterTest` 11、`OfficialMessagingPolicyTest` 7、`OfficialBotGatewayPolicyTest` 4（Mockito `HttpClient`，验证过期/超配额不发 HTTP）、`OutboundMediaServiceTest` 3、`OfficialTtsServiceTest` 6（含合成前窗口/配额拒绝、不产生合成/上传调用）、`ImChannelServiceTest` 11 通过；`ChatInterface.vue` 同步拆为 5 个 composable（`useChatMessages/useChatDigest/useChatSearch/useChatComposer/useChatSelection`），`npm run guard` 新增 `check-chat-composables.mjs`，前端 build/budget 与只读 Playwright 夹具通过。**未完成**：真实官方群发送、线上错误码（如 `40034100/40034128`）与多实例共享配额仍需线上 AppID/Secret、IP 白名单与实机回归。
- **2026-12-16 补强**：`OfficialTtsService` 现在先校验被回复消息归属、被动窗口/主动配额，再调用 GPT-SoVITS、复制群媒体与上传；拒绝原因以 `BizException(503)` 透出且不消耗合成/上传（控制器 catch 后退还积分）。`OutboundMediaService` 将渠道上限判断提前到通用 20MB 之前，官方超大文件提示「最大支持 5MB」；对应新增 `OutboundMediaServiceTest` 1 项与 `OfficialTtsServiceTest` 2 项。
