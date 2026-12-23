# IM 接入渠道（NapCat / SnowLuma / QQ 官方机器人）

> 2026-11-14 起支持后台切换；同一后端进程只启动一个渠道，保存后重启生效。

## 1. 渠道差异

| 渠道 | 登录入口 | 消息协议 | 身份 |
|---|---|---|---|
| NapCat | 二维码 `/api/system/napcat/qrcode-image` | OneBot 11 | QQ 号 |
| SnowLuma | noVNC 远程桌面 | OneBot 11 | QQ 号 |
| 官方机器人 | 添加机器人二维码 | 官方 WebSocket + OpenAPI | openid/member_openid |

## 2. 后台配置

系统管理中心 → **IM 接入**：

- NapCat：沿用 `napcat.api-url/token/webhook-token`
- SnowLuma：填写 OneBot HTTP 地址（默认 3000）、HTTP/Webhook token、noVNC（6081）、WebUI（5099）
- 官方机器人：**不在管理员页填 AppID/Secret**；由每个用户在「个人中心 → 官方机器人」填写自己的 AppID/AppSecret、机器人名称、添加机器人二维码 URL，并点“设为当前机器人”。管理员在「IM 接入」只负责切换 active 用户和渠道。

当前部署仍只允许一个 active 官方机器人（单 gateway）；表结构已按每用户一条设计（`user_official_bots`），后续多用户时再扩成每用户独立 gateway。

保存后需要**重启后端**。官方渠道只有在存在 active 官方机器人配置后才允许切换；官方二维码不是“客户登录 QQ”，而是“添加机器人到群/消息列表”。

## 2.1 官方机器人能力与限制

**已支持**

- 入站：文本、@（含全量模式 `mentions.is_you`）、纯 @、图片、引用、表情、结构化/扁平合并转发、多附件
- 出站：文本被动回复、网页回复（`reply` 段转 `msg_id+msg_seq`）、TTS 语音（`files` 上传 + `msg_type=7`）、**网页群图片/文件**（`OfficialImAdapter` 接入 `files` 上传 + `msg_type=7`，单文件 ≤5MB；图片可带回复，媒体与附加文本按两条发送；文件可随群消息被动回复，未选回复对象时按主动消息发送）
- 出站本地策略：`OfficialMessagingPolicy` 记录群事件首次接收时间（重启后回查入库时间），被动回复默认 60 分钟窗口；主动消息默认 Bot 30/分、单群 20/分、单群 1000/上海自然日，发送前本地拦截并提示，最终仍以官方返回为准
- 展示：`@昵称` 替换、引用框、转发卡片、语音消息、官方群未读红点、WebSocket 实时推送
- 权限：openid 绑定码、owner 自动可见、`/images/<type>/<openid>/` 群 ACL
- 群聊多选 → 合并分享，最多 20 条、合计 2000 字。先生成文字草稿，确认后发到当前群。附件显示占位文字。网页发送的最后一条群文字收到回执后，60 秒内可尝试撤回。

**私聊收件箱**

1. 发布时由 Flyway 应用 `V9_1__official_direct_messages.sql`。保留 V10 给后续向量迁移，合并该分支前需同步 V9.1。启用 QQ 官方渠道，切换机器人后重启网关，在管理员「IM 接入」确认实际连接状态。
2. 当前机器人所有者在「个人中心 → 官方机器人」查看收件箱。联系人来自 `C2C_MESSAGE_CREATE`，身份按用户、AppID、联系人 OpenID 隔离。私信保存在独立表中，不进入群历史、群检索或群广播。附件保存元数据和可用的 QQ 链接，临时链接可能过期。
3. 选择联系人可以发送文字、图片、音频、视频或文件，单个附件上限 5 MB。默认回复最近一条来信，私聊窗口为 60 分钟，每条最多 5 次。超时后须另行勾选主动发送并确认。平台可能限制主动额度或拒绝不支持的格式。未收到回执时先在 QQ 核对，避免重复发送。
4. 「AI 起草」仅填入输入框。自动回复默认关闭，按联系人单独开启。开启后新文字交给当前聊天模型处理，可能产生费用。发送 `/时间` 查看北京时间，`/帮助` 或 `/help` 查看菜单，`/ai 问题` 发起问答。纯附件不自动提交给模型。
5. 在开放平台配置已审核的 Markdown 模板（参数名 `content`）和指令键盘（按钮以文字命令发送 `/帮助`、`/时间` 或 `/ai`）。在后端设置 `OFFICIAL_DIRECT_TEMPLATE_ID` 和 `OFFICIAL_DIRECT_KEYBOARD_ID` 后重启。缺少任一项时发送文字菜单。设置错误或平台拒绝时不会自动补发。
6. 本地验收可用后端 `mvn test` 和前端 `npm run test:official`，浏览器测试会拦截全部 API 请求。上线前另用测试机器人和授权测试联系人验证消息权限、媒体格式、键盘回传及真实回执。

**限制**

- 单 active 机器人、单 WebSocket；`msg_seq` 计数默认 Redis 共享（`qqai:official:seq:*`，故障回退进程内）
- 断线重连优先 session resume（`op=6`，保存 `session_id + lastSeq`；6 秒内没有 READY/RESUMED 则回退 Identify，`op=9` 清空会话）。只能恢复官方保留窗口内的事件；回退 Identify 后的缺口不会自动回补
- 官方出站图片/文件已接线但本机未做真实官方群发送：验证止于单测/mock HTTP/只读浏览器夹具；需线上凭据与出口 IP 白名单做实机回归
- 群名不随机器人改名自动更新，使用 `previous_bot_name` 旧名替换
- 主动配额为进程内本地建模，多实例不共享；被动窗口过期直接拒发并提示（不会自动降级为主动）；NapCat/SnowLuma 单文件上限 20MB、官方 5MB，由 `capabilities.maxUploadMb` 下发

**排障要点**

- `11298/40023002`：服务器出口 IP 不在开放平台白名单
- `4009`：WebSocket 首帧竞态（已在 `onOpen` 内先绑定 socket）
- `40054005`：`msg_seq` 重复（已用 `OfficialReplySequencer` 递增）
- `40034024`：`msg_id` 无效/越权（已校验被回复消息属于本群）

## 2.2 SnowLuma 部署与联调（本地发行版 / Docker）

**形态一：Windows 本地发行版（推荐，当前机器就是这种）**

目录：`D:\SnowLuma-v2.2.1-win-x64`（**不要**放在 `D:\ai\Documents\qq-web` 下）

> **完整性标签坑**：qq-web 工作区目录带 Low 完整性标签，SnowLuma 的 `node.exe` 会继承 Low，
> 启动后弹「Node 完整性过低，当前进程可能无法连接 QQ」。把发行版放到 D 盘根目录（无标签 = Medium）
> 即可；组件控制已配置为经 explorer 中转启动，保证父进程是 Medium。

- 自带 `node.exe`（v24.22.1），**不要**用 PATH 里的 Node（版本不够，`launcher.bat` 会卡在版本检查）
- 「组件控制」页已注册 `SnowLuma` 组件：启动 = `<home>/node.exe index.mjs`，探测 5099，停止按端口 3000/3001/5099 结束（不按进程名杀，避免误伤 Vite/dsh）
- **自动启动**：当前渠道为 SnowLuma 时，登录/自动登录（`/api/auth/me`）后 3 秒由编排器经 explorer 拉起；渠道不是 SnowLuma 时跳过（避免与 NapCat 抢 3000/3001），仍可在组件控制页手动启动
- 登录流程：**先在本机 QQ 客户端登录（扫码或账号密码）→ 打开 SnowLuma 控制台 →「进程注入」→ 加载**；加载成功后 OneBot 的 3000 端口才开始监听
- 控制台带 `X-Frame-Options: DENY` 与 CSP `frame-ancestors 'none'`，**不能 iframe 内嵌**，只能新窗口打开

**形态二：Docker/Linux**

```bash
docker run -d --name snowluma \
  -p 3000:3000 -p 6081:6081 -p 5099:5099 \
  -v /opt/snowluma/data:/app/data \
  <snowluma-image>
```

端口含义：

| 端口 | 用途 |
|---|---|
| 3000 | OneBot 11 HTTP API（后端发消息用） |
| 6081 | noVNC 远程桌面（扫码登录用） |
| 5099 | SnowLuma WebUI（配置上报/账号） |

后台填写（系统管理 → IM 接入 → SnowLuma）：

- **OneBot HTTP 地址**：`http://<snowluma-host>:3000`
- **OneBot Token**：与 SnowLuma 的 HTTP token 一致
- **Webhook Token**：与 SnowLuma 上报配置里的 token 一致（后端用它校验入站）
- **WebUI**：`http://<snowluma-host>:5099`（本地版在这里登录）
- **noVNC**：`http://<snowluma-host>:6081`（仅 Docker 形态；留空则登录入口自动指向 WebUI）

SnowLuma 侧上报地址填：

```text
http://<后端地址>:8081/api/napcat/webhook
```

Token 与后台「Webhook Token」一致；否则后端会按 fail-closed 直接 503。

> SnowLuma 推送时**不发 Authorization**，而是用 accessToken 对请求体做 HMAC-SHA1，
> 放在 `X-Signature: sha1=<hex>`。后端两种都认（Bearer token / X-Signature），
> 所以这里填的 token 同时是「Bearer 校验值」和「签名密钥」。
>
> **必须把 `reportSelfMessage` 设为 true**（httpServers 与 httpClients 都要）：
> SnowLuma 默认不上报自己发的消息，网页里会「看不到自己说的话」。改完重启 SnowLuma。

**换 QQ 的高频坑（2026-12-18 实测）**：SnowLuma 的 `config/onebot_<QQ>.json` 是按登录账号分别保存的 `snapshot`。
旧号配置过 HTTP 客户端，不代表新号继承。新号默认 `httpClients: []`，它自己的日志仍会收到 `[Event]`，但只启用
HTTP/WS 服务端（`network startup applied ... adapters=2`），不会向铃音后端 POST；后端日志看不到对应入站请求。
在项目根目录先停止 SnowLuma，再运行 `node qqai-launcher/sync-snowluma-report.mjs`（加 `--check-only` 只检查）。
它从已有正常账号复用后端 URL 与令牌，为所有已知 QQ 补齐 `qqai-backend` 上报器并开启自身消息上报，写前备份，
不改其他适配器。重启 SnowLuma 后应见 `adapters=3`。再次换到从未登录过的 QQ 时也要执行并在之后重启 SnowLuma。
脚本与回归测试位于 `qqai-launcher/sync-snowluma-report.mjs`、`sync-snowluma-report.test.mjs`。

**保存后**：OneBot 地址/Token 会立刻应用到运行时；切换渠道本身仍需重启后端。
**测试配置**：现在会真的请求 `/get_login_info`（3 秒超时），返回「可达/未登录/在线 + QQ 昵称」；不再只回“已保存”。

**已知边界**：容器生命周期不由本项目管理（启动器只拉起后端/前端）；SnowLuma 的登录态、掉线重连由它自己负责。

## 2.3 能力位（capabilities）

`GET /api/system/im/status` 与 `/api/admin/im/config` 都会返回 `capabilities`，供前端决定按钮显隐。

**语义**：`true` = 当前代码已接线且该渠道支持；协议支持但业务未实现的保持 `false`，避免假支持。

| 字段 | NapCat | SnowLuma | 官方 | 说明 |
|---|---|---|---|---|
| loginQr | ✅ | ❌ | ❌ | |
| vncLogin | ❌ | ✅ | ❌ | 本地版实际用 WebUI |
| addBotQr | ❌ | ❌ | ✅ | |
| qqNumberIdentity | ✅ | ✅ | ❌ | 官方是 openid |
| historyBackfill | ❌ | ❌ | ❌ | 均未实现 |
| activePush | ✅ | ✅ | ✅ | |
| groupInfo / groupMemberList | ✅ | ✅ | ✅ | |
| recall | ✅ | ✅ | ❌ | OneBot `notice.group_recall` → 标记 recalled + WS 广播；官方无撤回事件 |
| privateMessage | ✅ | ✅ | ❌ | 会话 id `private_<对方QQ>`；网页可直接发文本，收到即入侧边栏 |
| officialDirect | ❌ | ❌ | ✅ | OpenID 私聊独立收件箱，不用于 QQ 号绑定发码 |
| fileSend | ✅ 20MB | ✅ 20MB | ✅ 群聊 5MB | NapCat/SnowLuma 群聊 `upload_group_file`、私聊 `upload_private_file`；官方群走 `files` 上传 + `msg_type=7`；附件按钮与上限按能力位显隐/提示 |
| forwardSend | ✅ | ✅ | ❌ | 多选消息 → `send_group_forward_msg`，最多 20 条 |
| reaction | ✅ | ✅ | ❌ | OneBot `set_msg_emoji_like`；文字气泡 hover「表情」；只存聚合计数 |
| poke | ✅ | ✅ | ❌ | 出站 `send_group_poke`（SnowLuma 回退 `group_poke`）；入站 notify/poke → WS 提示 |

## 3. 启动行为

- `napcat`：启动 NapCat 组件
- `snowluma`：不启动 NapCat，后端使用 `im.onebot.*` 指向外部 SnowLuma（需管理员自行启动容器）
- `official`：不启动 NapCat；`OfficialBotGateway` 连接官方 WebSocket

## 4. 统一接入入口

`GET /api/system/im/admission`：

- NapCat：`type=qr`
- SnowLuma：`type=vnc`（仅 ADMIN；普通用户返回 `type=none`）
- 官方：`type=qr`，图片来自当前 active 用户配置的添加机器人二维码

前端 `LoginModal.vue` / `UserMenuPopover.vue` 按 `type` 渲染，不再写死 NapCat。

## 5. 官方通道能力边界

- 群全量消息需群主在机器人资料页开启“接收所有消息”
- 没有历史消息回捞
- 没有 QQ 号，只有 openid/member_openid
- 群信息接口可能白名单；群名可能拿不到
- 主动消息有频控，群主可关闭主动发言
- 当前支持群文本、@、图片、TTS 语音与网页群图片/文件出站；`GROUP_AT_MESSAGE_CREATE` → AstrBot → 官方被动回复；`GROUP_MESSAGE_CREATE` 只入库不自动回复，网页可在源消息被动窗口内回复（默认 60 分钟，超窗或未知时间拒绝并提示）
- 图片/TTS/文件后续接入

## 6. 数据

- `Message.groupId` 存 group_openid；`Message.userQq` 存 member_openid；字段长度已扩到 100
- `user_official_bots` 每用户一条 AppID/Secret/二维码，当前同一时间只允许一条 active
- `Group.ownerQq` 官方模式存 AppID（官方没有 QQ 号）
- 现有 QQ 绑定/群 ACL 不会自动匹配 openid；后续需要 openid 绑定表/一次性绑定码

### 旧库迁移（回退多机器人后残留列）

若 `messages` / `chat_groups` 保留旧 `bot_id NOT NULL` 且实体已不再写入，官方消息会报 `Field 'bot_id' doesn't have a default value`。执行：

```sql
ALTER TABLE messages MODIFY bot_id BIGINT NULL DEFAULT 1;
ALTER TABLE chat_groups MODIFY bot_id BIGINT NULL DEFAULT 1;
```

Hibernate `ddl-auto=update` 不会自动放宽已有列长度；`message_id/user_qq/self_qq` 需要显式 `ALTER TABLE`。

### 旧库迁移（message_id 全局唯一 → 复合唯一，2026-11-23）

QQ 官方 message_id 仅在群内唯一，跨群会重复。早期 `@Column(unique = true)` 经 `ddl-auto=update` 在 `messages.message_id` 上建了**全局唯一索引**，导致跨群相同 message_id 的消息入库冲突被静默丢弃。实体已改为复合唯一约束 `uk_group_msgid (group_id, message_id)`；旧库需手工迁移（`ddl-auto=update` 不会自动删除旧唯一索引）：

```sql
-- 0. 先备份（必须）：mysqldump -u root -p qq_chat messages > messages.bak.sql

-- 1. 确认旧唯一索引名（通常是 UK_xxx 或 message_id）
SHOW INDEX FROM messages WHERE Column_name = 'message_id';

-- 2. 删除重复的 (group_id, message_id)，只保留 id 最小的一条
--    否则第 4 步建唯一索引会失败；先看会影响多少行：
SELECT group_id, message_id, COUNT(*) c FROM messages
WHERE message_id IS NOT NULL AND message_id <> ''
GROUP BY group_id, message_id HAVING c > 1;

DELETE m1 FROM messages m1
JOIN messages m2
  ON m1.group_id = m2.group_id
 AND m1.message_id = m2.message_id
 AND m1.message_id IS NOT NULL AND m1.message_id <> ''
 AND m1.id > m2.id;

-- 3. 删除 message_id 上的全局唯一索引（索引名以第 1 步查询为准）
ALTER TABLE messages DROP INDEX <旧唯一索引名>;

-- 4. 建复合唯一索引
ALTER TABLE messages ADD UNIQUE KEY uk_group_msgid (group_id, message_id);
```

注意：`message_id` 可空，MySQL 唯一索引允许多个 NULL，复合约束对历史空值安全。
新库由 `init-mysql.sql` 直接建好 `uk_group_msgid`，无需手工迁移。
