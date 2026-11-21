# QQ 官方机器人对接收尾计划

> 基线：2026-11-22，当前提交 `185dc63`
> 状态：P0 实时/引用已修，P1 官方 TTS 已实现并实测发送成功，P2 多附件批量下载已完成；P3 normalizer 重构仍待做。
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

## 5. 完成标准

- 官方两个测试群全部通过：文本、@、图片、引用、转发、语音、TTS
- 页面无需刷新即可看到新消息和未读红点
- 后端全量测试绿 + 前端 build/guard 绿
- 文档 `doc/IM-CHANNEL.md` 同步能力边界
