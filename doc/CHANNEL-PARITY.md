# 渠道功能对照（NapCat / SnowLuma / 官方机器人）

> 2026-11-24 审计：NapCat / SnowLuma 同为 OneBot 11，官方走 OpenAPI。下表只列**代码里真实实现**的能力，
> 并标出因渠道更换而出现的差异。证据来自 `backend/src/main/java/com/qqai/` 与真实联调记录。

## 1. 能力矩阵

| 能力 | NapCat | SnowLuma | 官方机器人 | 说明 |
|---|---|---|---|---|
| 群消息接收 | ✅ | ✅ | ✅ | SnowLuma 需 `X-Signature` 校验（已支持） |
| 自己发的消息回显 | ✅ 默认 | ✅ **需 `reportSelfMessage: true`** | ✅ 需发送后手动落库 | SnowLuma 默认 false，已配置 |
| 发送群文本 | ✅ | ✅ | ✅ 被动回复 | |
| 发送 @ | ✅ | ✅ | ✅ openid | |
| 图片接收 | ✅ | ✅ | ✅ | SnowLuma 走 `get_file`/URL |
| 图片发送 | ✅ | ✅ **2026-11-24 实测**（file:// 段 → 入库本地图片） | ✅ 本轮接线（单测 + mock，未真机） | 官方 `files` 上传（`file_type=1`，≤5MB）→ `msg_type=7`；图文分两条顺序发送，图片可带 `msg_id/msg_seq` |
| 语音接收 | ✅ | ✅ | ✅ | amr/silk 都会转 mp3（ffmpeg + pysilk） |
| 语音发送 | ✅ | ✅ **2026-11-24 实测**（wav → amr/silk → 转 mp3 入库） | ✅ 两步上传 | 官方：files 上传 + msg_type=7 |
| 文件接收 | ✅ | ✅ | ✅ | 落 `/images/file/` |
| 文件发送 | ✅ 网页附件（≤20MB） | ✅ **2026-11-25 实测**（`send-media` → `upload_group_file` / `upload_private_file`） | ✅ 本轮接线（≤5MB，主动上传） | 官方 `files` 上传（`file_type=4`）→ `msg_type=7`；网页附件按钮由 `capabilities.fileSend/maxUploadMb` 控制；官方仅群聊 |
| 引用消息 | ✅ | ✅ | ✅ | 官方 `msg_elements` 递归 |
| 合并转发接收 | ✅ | ✅ **2026-11-24 实测**（FORWARD + forwardContent 两个节点） | ✅ | OneBot `get_forward_msg`；官方扁平摘要回退 |
| 合并转发发送 | ✅ **2026-11-25 实测** | ✅ **2026-11-25 实测** | 文字合并分享 | 原生转发仅限 OneBot。官方群先生成可编辑草稿，最多 20 条 |
| 撤回同步 | ✅ **2026-11-24 实测** | ✅ **2026-11-24 实测** | ❌ | `notice.group_recall` → `messages.recalled` + WS `message_recalled` |
| 表情回应 | ✅ **2026-11-25 实测** | ✅ **2026-11-25 实测** | ❌ | `set_msg_emoji_like` 出站；入站 `group_msg_emoji_like` 只存聚合计数 |
| 戳一戳 | ✅ **2026-11-25 实测** | ✅ **2026-11-25 实测**（回退 `group_poke`） | ❌ | 出站 `send_group_poke`，unknown action 时回退；入站 notify/poke 走 WS 提示 |
| 私聊消息 | ✅ 文本+图片/语音 **2026-11-25** | ✅ 同左 | 本地模拟通过 | OneBot 使用 `private_<对方QQ>`。官方使用个人中心的 OpenID 收件箱，支持文字、附件和 AI 回复 |
| 群成员列表 | ✅ 本地库 + OneBot | ✅ 同左 | ✅ openid 绑定 | |
| 群信息 / 头像 | ✅ | ✅ | ✅ | 头像用 qlogo |
| 历史消息回捞 | ❌ | ❌ | ❌ | 未暴露入口 |
| 主动群发 | ✅ | ✅ | ✅ 受官方频控 + 本地提前建模 | 默认 Bot 30/分、单群 20/分、单群 1000/日（上海自然日），环境变量可调；本地超限不发 HTTP |
| 被动回复窗口 | ✅ | ✅ | ✅ 60 分钟 + 每条最多 5 次 | 首次接收时间记录，重复事件不续期；重启回查入库接收/发送时间，未知时间拒绝；`official.messaging.passive-window-minutes` 可调 |
| 未读 / 已读 | ✅ | ✅ | ✅ | `group_read_state` |
| 实时推送 | ✅ | ✅ | ✅ | 前端 WS |
| 二维码登录 | ✅ NapCat | ❌ 改为「进程注入」 | ✅ 添加机器人 | |
| 组件启停 | ✅ | ✅ 新增（explorer 中等完整性） | — | |
| NapCat 专用接口 | ✅ | 🚫 不可用 | 🚫 | `/api/system/napcat/*` 只对 NapCat 有意义 |

> **2026-12-16 官方渠道验收口径**：接口/适配器/网关/策略共 33 项定向测试通过（含 `OfficialImAdapterTest` 11、`OfficialMessagingPolicyTest` 7、`OfficialBotGatewayPolicyTest` 4、`ImChannelServiceTest` 11），出站服务测试 3 项与 TTS 测试 6 项通过（含合成前窗口/配额拒绝）；官方出站 HTTP 用 Mockito 替代，不代表真实 QQ 平台群已发送。前端只读 Playwright 夹具验证 `maxUploadMb=5` 展示、消息/日报/标签搜索/输入发送；真实官方媒体发送与线上频控错误码映射仍需线上凭据与 IP 白名单回归。配置项见 `backend/src/main/resources/application.yml` 顶部 `official.messaging.*`（均支持 `OFFICIAL_*` 环境变量覆盖）。

## 2. 因「配件更换」出现、已修复的差异

1. **SnowLuma 推送 401**：它不发 Authorization，而用 `X-Signature: sha1=HMAC_SHA1(accessToken,body)`。
   已加 `common/OneBotSignature`，Bearer 与签名都认。
2. **看不到自己发的消息**：SnowLuma 的 `httpServers/httpClients.reportSelfMessage` 默认 false。
   已改 true（配置在 `config/onebot_<uin>.json`，每个 QQ 一份）。
3. **组件控制页仍显示 NapCat 二维码**：该卡片原为写死，SnowLuma 渠道下会去拉不存在的 NapCat 二维码。
   已改为渠道感知（NapCat 二维码 / SnowLuma 控制台 / 官方添加机器人）。
4. **多个绑定 QQ 时群列表缺群**：按 groupId 去重只保留一个 owner，已改为 `(groupId, ownerQq)`。

## 3. 仍然缺失、但与渠道无关

- **私聊**：`RootWebhookController` 只处理 `message_type=group`；NapCat 时代也没有入库。
- **撤回**：没有订阅 `notice` 事件，群里撤回后网页不会同步。
- **合并转发发送**：只支持接收，没有「把网页消息打包转发」的入口。
- **历史回捞**：`capabilities.historyBackfill` 对三个渠道都是 false。

## 3.1 2026-11-24 真机验证（SnowLuma）

| 场景 | 做法 | 结果 |
|---|---|---|
| 图片发送 | OneBot `send_group_msg` + `image.file=file:///...png` | 成功，入库 `/images/images/<群>/...jpg`，文件落盘 |
| 语音发送 | `record.file=file:///...wav` | 成功，转码为 `/images/voice/<群>/...mp3` |
| 合并转发接收 | `send_group_forward_msg` 两个节点（走自己消息回传） | `message_type=FORWARD`，`forwardContent` 含两个节点 |

测试消息均已撤回；SnowLuma 需 `runtime.json` 的 `hookAutoLoad=true` 才能在启动时自动注入已运行的 QQ。

## 4. 排查提示

- 消息不入库：先看 `post_type/message_type`，非 group 会被直接丢弃。
- SnowLuma 全 401：抓一次请求头，确认是 `X-Signature` 而非 `Authorization`。
- 自己消息缺失：查 `SELECT COUNT(*) FROM messages WHERE user_qq=self_qq` 是否为 0。
- NapCat 专属页面报错：确认 `im.provider` 与页面是否匹配（NapCat 登录卡已做渠道判断）。
