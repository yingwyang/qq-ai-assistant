# 系统页面与文案更新计划

> 评估日期：2026-12-17  
> 评估基线：`1b77055`（模型选择器 UI 优化）；后端 `691` 项测试基线不变  
> 状态：**C0–C4 已实施并验收（2026-12-17）**。C3–C4 在同日后续轮次完成，记录见文末「七、C0–C2 实施记录」与「八、C3–C4 实施记录」；下方评估范围、原则与问题清单保留为当轮依据。

## 一、结论

近两天的功能迭代速度超过了界面说明与使用文档的同步速度。问题不是缺功能，而是用户看到的页面、后台导览和帮助文档仍在描述旧模型、旧认证规则或旧渠道能力。

本次评估确认了四组事实：

1. **当前实际规模**：管理后台有 **17 个页面**，组件控制按服务端描述符展示 **5 个组件**，IM 接入支持 **3 个渠道**，站内使用文档有 **26 篇**。
2. **旧数字/旧名称仍留在多处**：后台导览写「16 个页面」且漏了邀请码管理；站内欢迎页写「13 个页面」、仍从 NapCat 单一渠道讲起；登录弹窗和后台导航元数据仍只列 AstrBot、NapCat、GPT-SoVITS 三件套。
3. **存在会直接误导操作的文案**：修改密码输入框与两份注册表单仍按最小 6 位校验，后端实际要求 8–64 位且同时含大小写字母和数字；登录页还保留一段已无法触发的「暂不支持自助找回」死弹窗；邀请码页把「注册开放」与「注册需要邀请码」混成一个开关。
4. **站内文档整体滞后**：26 篇文档的 `updated` 全部停在 2026-09-16 至 2026-10-29；已核实至少 **14 篇**有过期事实、旧接口或明显能力缺口。另有根级 `doc/README.md` 与新版部署/运维口径冲突。

先处理事实错误，再补齐新功能说明，最后做术语和语气统一。不要先做一轮纯风格润色，把错误规则或旧能力继续包装得很整齐。

## 二、范围与原则

### 范围

- 前端公开页面、用户中心、登录/注册弹窗、管理后台页面与页面内提示。
- 站内文档 `frontend/src/docs/**`、根级 [README](../README.md)、[用户手册](user-manual.md) 与历史技术总览 [doc/README.md](README.md)。
- 仅修改展示文案时，可同步后端 `ImChannelService#providerOptions()` 的渠道卡片说明字面量；不改变接口、权限、配额或业务判断。

### 不做的事

- 不改后端校验规则、Redis/限流/退款/官方消息策略。
- 不新增产品或品牌改名。沿用「铃音 QQ 对话」为产品名，「QQ AI 助手」只作副标题/说明词。
- 不把尚未真机验收的官方能力写成「已实测」或「官方保证」。文案口径是「已接入；受本地预检与开放平台最终结果约束」。
- 不为了文案新增一整套 UI 框架。新增说明块复用现有暖砂令牌与 `AdminPageHeader`、`StatePanel` 等现有模式。

## 三、问题清单与改法

### P0：事实性错误，先修

| ID | 位置与证据 | 问题 | 计划改动 |
|---|---|---|---|
| C-01 | [UserCenter.vue](../frontend/src/views/UserCenter.vue) 第 362 行；[LoginPage.vue](../frontend/src/views/LoginPage.vue) 第 468 行；[UserLogin.vue](../frontend/src/components/UserLogin.vue) 第 208 行 | 仍写「至少 6 位」或按 `length < 6` 校验。后端实际正则位于 `AuthController`、`AdminController`：8–64 位，必须含大写、小写和数字，只允许字母、数字与 `@$!%*?&`。 | 新增共享 `frontend/src/utils/passwordPolicy.js`（规则正则、错误文案、输入提示），三个入口统一使用。文案统一为「8–64 位，需同时包含大写字母、小写字母和数字」。不要只改 placeholder，注册前的前端校验也要一致。 |
| C-02 | LoginPage 第 290–305 行的旧「忘记密码说明」及 `showForgotDialog` 状态/CSS | 页面已跳转 `/reset-password`，该弹窗没有触发入口，却保留「未绑定邮箱、暂不支持自助找回」的旧说明；搜索或后续复用时会造成误导。 | 删除旧弹窗、状态、CSS 与死样式；只保留跳转找回密码页。登录页与 `UserLogin` 的密码规则、邀请码说明统一引用共享文案。 |
| C-03 | [welcome.md](../frontend/src/docs/getting-started/welcome.md) 的「开始之前」；[quick-start.md](../frontend/src/docs/getting-started/quick-start.md) 的开始前与注册表；[deployment.md](../frontend/src/docs/development/deployment.md) 第 48、124、248 行 | 初始管理员密码仍写「在首次启动日志里」或「打印一次」。实际是随机写入 `backend/data/initial-admin-password.txt`，日志只提示路径；设置了 `ADMIN_INIT_PASSWORD` 才采用指定值。同页甚至同时写了两种矛盾说法。 | 统一为「未设置 `ADMIN_INIT_PASSWORD` 时，随机密码写入 `backend/data/initial-admin-password.txt`，不打印到日志；首次登录后改密并删除文件」。部署清单、安全清单、站内欢迎页和快速上手一起改。 |
| C-04 | [LoginPage.vue](../frontend/src/views/LoginPage.vue) 的 `statusItems` 与 `loadSystemStatus`；[LoginModal.vue](../frontend/src/components/LoginModal.vue) 第 9–83 行；[useAdminNav.js](../frontend/src/composables/useAdminNav.js) 第 62 行 | 登录页只取 `napcat/astrbot/gptsovits` 三个键；登录弹窗硬编码三套启停按钮；后台导航元数据里还保留只写三件套的旧副标题。现状是 5 个组件，Embedding 无 WebUI，SnowLuma 为外部渠道。 | 登录页改为读取现有公开接口 `/api/system/component-status` 的全部返回项，按当前 5 个 id 显示名称与状态，未知 id 回退显示原 id。登录弹窗删掉硬编码启停区，改为共享只读状态摘要 +「前往系统管理中心 → 组件控制」入口，保留当前渠道的扫码/远程登录区域。`useAdminNav` 的旧副标题删除或收口到唯一页头来源，不能再保留过时三件套说法（见 C-15）。 |
| C-05 | [architecture.md](../frontend/src/docs/development/architecture.md) 第 168、173 行；[deployment.md](../frontend/src/docs/development/deployment.md) 第 48、124、248 行；[api-reference.md](../frontend/src/docs/development/api-reference.md) 第 173–177、188 行 | 旧文档仍把令牌黑名单写成重启即失效的 Caffeine 内存，把组件接口写成 `component-status` 三键和 `start-astrbot` 等旧端点；注册参数表没有 `inviteCode`。与 12 月 15–16 日的 Redis 共享状态、统一组件 API、邀请码和找回密码实现不一致。 | 以当前 `SecurityConfig`、`JwtAuthenticationFilter`、`SystemController`、`AdminController`、`AuthController` 和 [INVITE-REGISTRATION.md](INVITE-REGISTRATION.md) 为准重写相关章节。明确 Redis 故障回退内存的行为、统一 `/api/system/components` 及兼容旧端点、找回密码路径、注册 `inviteCode`。 |
| C-06 | [ai-chat.md](../frontend/src/docs/guide/ai-chat.md) 第 159 行、模型设置节；[credits.md](../frontend/src/docs/guide/credits.md) 第 99 行、[ai-summary.md](../frontend/src/docs/guide/ai-summary.md) 第 142–146 行 | AI 对话指南写「目前没有自动退费」，积分文档却写调用失败可退费；官方 TTS/出站已增加合成为零、预检拦截及失败退还的保护。文档没有区分「未发起合成的不扣费」「合成/上游失败按链路退还」「超时或结果不确定需人工核对」。 | 先按当前控制器与 Service 的实际退费分支列一张小表，再更新三篇文档的失败计费口径；不要把所有失败一律写成自动退款。同时把模型选择器说明从「原生下拉」改为按提供商分组、可搜索的 `ModelPicker`，并说明后台 AstrBot 配置与个人设置的关系。 |

### P1：新功能已上线，但页面/引导没有讲清

| ID | 位置 | 现状与风险 | 计划改动 |
|---|---|---|---|
| C-07 | [AdminInviteCodes.vue](../frontend/src/views/admin/AdminInviteCodes.vue) 页头；LoginPage/UserLogin 的邀请码输入；[account.md](../frontend/src/docs/guide/account.md) 第 133 行、quick-start | 页头「注册开关开启后生效」把 `APP_REGISTRATION_ENABLED` 和 `REGISTRATION_REQUIRE_INVITE` 混为一谈。两份注册表单一个写「开启注册门禁时必填，可留空」，一个写「如未开放注册可留空」，在门禁开启时容易让用户误以为可以留空。账号文档只描述「注册开关关闭」，没有邀请码流程。 | 页面副标题改为「生成、查看与停用注册邀请码；仅当管理员开启注册门禁时参与校验」。页内加一条说明：注册开放由 `APP_REGISTRATION_ENABLED` 控制，是否必须邀请码由 `REGISTRATION_REQUIRE_INVITE` 控制；邀请码 8 位、不区分大小写，停用/过期/用尽后不可用，已消耗次数不退回。两份表单 placeholder 统一为「邀请码（开启注册门禁时必填）」，辅助说明写清「未开启门禁时可留空」。快速上手、账号文档补上邀请码步骤和错误提示。 |
| C-08 | [UserOfficialBotPanel.vue](../frontend/src/components/UserOfficialBotPanel.vue) 的配置步骤；[AdminImChannel.vue](../frontend/src/views/admin/AdminImChannel.vue) 官方机器人区；`ImChannelService#providerOptions()` 的渠道描述 | 页面已有 AppID/Secret/二维码或分享链接配置，但配置步骤仍只说上传二维码；官方渠道已支持群文本、@、图片、TTS 语音、群图片/文件出站（单文件 5MB），仍不支持撤回、私聊、合并转发、表情回应、戳一戳；页面没有告诉用户 60 分钟被动窗口与本地主动频控，用户只能等报错。后端渠道卡仍写「客户自行认证」等泛化描述。 | 用户面板步骤 2 改为「上传二维码图片，或粘贴 QQ 开放平台提供的官方分享链接」。增加折叠说明「官方群能力与限制」：单文件 ≤5MB；图片带文字回复分两条发送；文件按主动消息上传；默认被动窗口 60 分钟；本地默认主动限流 Bot 30/分钟、单群 20/分钟、单群 1000/天；以开放平台最终返回为准。AdminImChannel 同一区块放同一口径的简要提示并链接站内官方渠道文档。后端只改三张渠道卡描述为「本机 NapCat · QQ 扫码登录」「外部 SnowLuma · noVNC/进程注入」「QQ 官方机器人 · 用户自助认证」。 |
| C-09 | [AdminComponents.vue](../frontend/src/views/admin/AdminComponents.vue) 卡片与 [useAdminNav.js](../frontend/src/composables/useAdminNav.js) 元数据 | 组件描述符已有 `displayName/capability/autoStart/actions`；后台导航元数据仍写三组件；页面未显示 `autoStart`，用户不知道某组件登录后会不会自动拉起，也不知道某动作是否被后端允许。 | `AdminComponents` 页头保留现有「QQ 渠道、AI 对话、语音合成与 RAG Embedding 等组件的启停与状态」，并同步替换导航旧元数据。每张卡加「登录后自动启动 / 仅手动启动」徽标；说明自动启动只拉起 `enabled !== false && autoStart !== false` 的组件。不支持的 `actions` 按钮隐藏或禁用并给 title 原因。组件文案统一用「人格」，不再混用「人设/智能体」。 |
| C-10 | [guide/admin.md](../frontend/src/docs/guide/admin.md) 开头与 16 行速查表、组件/配置/AstrBot 三段；[welcome.md](../frontend/src/docs/getting-started/welcome.md) 核心能力表与流程图 | 后台导览写 16 个页面，实际 17 个，缺「邀请码管理」；组件控制仍只列 AstrBot / NapCat / GPT-SoVITS；配置管理仍描述旧「5 组固定配置 + 单字段编辑」，与已重构的双栏分组目录、搜索/筛选、按组编辑、脏态及字段校验不符。欢迎页只讲 NapCat，缺少 SnowLuma、官方机器人、RAG 知识库、邀请码、外观设置。 | 重写欢迎页的「谁能用/核心能力/工作流程/开始之前」四段：消息接入写三渠道、处理写摘要与对话、存储写归档与媒体保留、知识库写 RAG 与 Embedding 可选服务；开始之前密码指向文件。管理导览表格增至 17 项并补邀请码管理、新版配置管理、组件卡片 autoStart 与官方能力摘要。流程图区分「QQ 渠道」与 AstrBot / GPT-SoVITS / Embedding。 |
| C-11 | `frontend/src/docs/getting-started/system-config.md` 第 155、161 行；[troubleshooting-playbook.md](../frontend/src/docs/development/troubleshooting-playbook.md) 第 110、171 行；[faq/components.md](../frontend/src/docs/faq/components.md)；[faq/messages-not-arriving.md](../frontend/src/docs/faq/messages-not-arriving.md)；[guide/messages.md](../frontend/src/docs/guide/messages.md) 第 129 行 | 系统配置仍称 `component-status` 只返回三个对象；排障清单仍以 6100/6185/8000 三端口和一键三组件为主；组件 FAQ 没有 SnowLuma、Embedding、DEGRADED/FAILED 状态与 autoStart；收消息 FAQ 以 NapCat 为唯一入口；消息指南把「媒体管理」写成在「数据维护」内，实际是后台顶层页面。 | 把组件排障改为先分渠道（NapCat/SnowLuma/官方网关），再分组件（含 Embedding 仅手动启动、降级 = 连续探测失败、失败看 `lastError`）。命令统一用 `/api/system/components` 并注明登录后读取；旧状态端点只作兼容说明。路径统一为「系统管理中心 → 媒体管理」或「→ 组件控制」。 |
| C-12 | [PaymentDialog.vue](../frontend/src/components/credits/PaymentDialog.vue) 的支付方式说明；[SubscriptionDashboard.vue](../frontend/src/components/credits/SubscriptionDashboard.vue) 的「30 天权益」 | 在线支付项同时显示「未开通」与「如已接入可由管理员开启」，暗示存在可开启通道；会员月卡副标题把 30 天写死，而套餐数据含 `durationDays`；月卡每日发放改为随签到后，购买页应说明权益如何到账。 | 在线支付未实现时只保留「未开通 · 当前仅支持人工确认收款」，删除假设性说明。卡面时长读取 `plan.durationDays`。在会员说明处补一句「月卡每日额外积分随每日签到发放，小月卡 +100、大月卡 +300，同时持有叠加为 +400（默认值，以规则配置为准）」。 |
| C-13 | [UserCenter.vue](../frontend/src/views/UserCenter.vue) 的账号安全/邮箱/QQ 绑定；[CreditsDashboard.vue](../frontend/src/components/credits/CreditsDashboard.vue) 的汇总叫法 | 邮箱字段没有说明它用于找回密码；个人资料修改后不会提示影响。积分页用「一共领到/一共用掉」等口语，和后台「累计获得/累计消耗」不统一。 | 邮箱旁补「用于找回密码；请填写常用且可收信的邮箱」；QQ 绑定说明中渠道名称改为动态或写「当前 OneBot 渠道（NapCat / SnowLuma）」。积分汇总统一使用「积分余额 / 累计获得 / 累计消耗 / 积分明细」，保留当前清爽版式与已动态化的签到说明。 |

### P2：一致性与打磨项

| ID | 位置 | 改法 |
|---|---|---|
| C-14 | [HomeView.vue](../frontend/src/views/HomeView.vue)、[Sidebar.vue](../frontend/src/components/Sidebar.vue)、[UserMenuPopover.vue](../frontend/src/components/UserMenuPopover.vue)、[AstrBotChat.vue](../frontend/src/components/AstrBotChat.vue) | 统一产品名与功能名：侧栏产品名「铃音 QQ 对话」，页面标题写清产品名，不用「QQ AI 助手」作第二个品牌；用户功能统一叫「AI 助手」，只有组件/配置/技术文档中才写 AstrBot；侧栏首项「对话」改为「群聊」；用户菜单「帮助与反馈」只有文档入口，改为「帮助与文档」并删除 `Sidebar.vue` 中已无入口的外部反馈死函数。首次引导若仍留旧「智能体/人格」称呼一并统一。 |
| C-15 | `useAdminNav.js`、各 `views/admin/*.vue` 的 `AdminPageHeader` | 导航元数据中的 `subtitle` 与各页手写的 `AdminPageHeader subtitle` 已出现两份口径，而且元数据副标题没有渲染在页面上。保留真正渲染的页头为主，或让页头从 `ADMIN_TABS` 单一读取；不同页面不要各自维护另一套说法。同步页头：数据维护补「冷热分离」，媒体管理补「保留策略」，用户管理补「积分总览」。 |
| C-16 | [PaymentDialog.vue](../frontend/src/components/credits/PaymentDialog.vue)、后台按钮与空态 | 保留企业级计划约定的「确认支付 ¥金额」主按钮；结果第二步统一用「订单已提交」，后续步骤写清由管理员确认收款后生效，不用模糊的「操作成功」。统一中文标点与动作结果提示，已有 `ConfirmDialog`、`StatePanel`、`Toast` 继续复用，不新增原生弹窗。 |
| C-17 | [doc/README.md](README.md) 与 [user-manual.md](user-manual.md) | `doc/README.md` 同时保留旧端口、旧三组件启停、旧登录流程和旧数据库说明，已经不能作为当前技术总览。将其改为带明确日期的历史归档入口，正文保留给历史追溯，并指向根 README、CODE_WIKI、IM-CHANNEL 与站内文档；不要再让两套 README 同时充当「当前事实」。`user-manual.md` 已更新官方渠道出站与频控，补邀请码、外观风格、找回密码/组件五件套的一致术语即可。 |

## 四、统一用词表

实施时按这张表替换，避免以后同类页面再各写一套：

| 概念 | 统一写法 | 避免 |
|---|---|---|
| 产品 | 铃音 QQ 对话（说明词可用「QQ AI 助手」） | 把 QQ AI 助手当第二个产品名；铃音QQ对话无空格混排 |
| 群消息界面 | 群聊 / 群消息 | 对话（与 AI 对话混淆） |
| AI 功能 | AI 助手 / AI 对话 / AI 摘要 / 群日报 | 用户界面直接称 AstrBot；AstrBot 只用于服务和配置 |
| 人格 | 人格 / AstrBot 人格 / 我的人格 | 智能体、人设混用 |
| QQ 渠道 | NapCat、SnowLuma、QQ 官方机器人；统称「QQ 渠道」 | 官方 Bot、官方通道、QQ 机器人混用 |
| 组件 | AstrBot、NapCat、SnowLuma、GPT-SoVITS、Embedding（RAG 向量服务） | 固定三件套；把 Embedding 叫模型或脚本 |
| 密码规则 | 8–64 位，需同时包含大写字母、小写字母和数字；可用 `@$!%*?&` | 至少 6 位；至少 8 位（会漏上限） |
| 邀请注册 | 注册开放；注册需要邀请码（门禁）；邀请码有效/已停用/已过期/已用尽 | 把两个开关都叫「注册开关」；开启门禁时仍写可留空 |
| 官方限制 | 本地预检、默认 60 分钟被动窗口、Bot 30/分钟、单群 20/分钟、单群 1000/天、单文件 ≤5MB、以开放平台最终返回为准 | 承诺一定成功；把本地默认值写成平台永久的固定规则 |
| 积分 | 积分余额、累计获得、累计消耗、积分明细 | 一共领到、一共用掉、钱/现金混写成积分 |
| 外观 | 界面风格：暖砂 / 经典蓝；外观主题：浅色 / 深色 / 跟随系统 | 把「深色」与「暖砂」说成同一维度 |

## 五、实施顺序与文件边界

按下面的顺序提交，每一批独立可回滚，不把文档大改和业务功能塞进同一提交。

1. **C0 规则与防回归（P0，先做）**
   - 新增 `frontend/src/utils/passwordPolicy.js` 与 `frontend/scripts/check-copy-drift.mjs`，把上面 C-01、C-02 的文案与校验统一，并纳入 `npm run guard`。
   - 修改 `UserCenter.vue`、`LoginPage.vue`、`UserLogin.vue`；删除登录页死弹窗。
   - 验收：最小 8 位密码可在前端被正确接受/拒绝；6 位与缺大写/数字/小写均被前端拦截且提示为 8–64 位规则；无死弹窗 DOM。

2. **C1 登录与组件状态收口（P0）**
   - 修改 `LoginPage.vue`、`LoginModal.vue`、`useAdminNav.js`，新增共享组件状态展示小组件（或复用 `useComponentControl` 的投影）。
   - 登录页状态读取公开接口全部项并展示当前 5 个组件；登录弹窗只保留渠道登录与只读状态；后台导航标题修正。
   - 验收：登录页/登录弹窗不再出现三组件硬编码；公开接口新增组件键时页面不丢项；普通用户仍能扫码登录，管理员可跳到组件控制。

3. **C2 渠道、邀请码与交易文案（P1）**
   - 修改 `UserOfficialBotPanel.vue`、`AdminImChannel.vue`、`AdminInviteCodes.vue`、`AdminComponents.vue`，以及 `ImChannelService#providerOptions()` 三个描述字面量。
   - 修改 `PaymentDialog.vue`、`SubscriptionDashboard.vue`、`CreditsDashboard.vue` 的对应文案；不改价格、权限、退款或限流逻辑。
   - 验收：官方渠道页面能同时看到「支持什么、限制是什么、以谁为准」；邀请码页说明两个开关不同；订阅页时长来自接口；组件卡片显示自动启动标记。

4. **C3 站内文档全量复核（P1）**
   - 先重写 14 篇已核实文档：`getting-started/welcome`、`quick-start`、`system-config`；`guide/admin`、`account`、`ai-chat`、`messages`；`faq/components`、`faq/messages-not-arriving`、`faq/login-account`；`development/api-reference`、`architecture`、`deployment`、`troubleshooting-playbook`。
   - 剩余 12 篇逐页核对，只对确认有变化的正文和 `updated` 日期更新。统一 frontmatter 的 `updated: 2026-12-17`，不把未复核页面批量改日期凑数。
   - 文档 guard 检查禁用旧口径：`13 个页面`、`16 个页面`、`至少6位`、`暂不支持自助找回`、`打印到日志`/`打印一次`、`component-status` 三键描述、固定三组件列表。需要对历史复盘保留旧说法的文档，用显式历史段落标记并排除检查。
   - 验收：站内 `/docs` 每篇可打开；无死链；新账号、新管理员能只靠欢迎页 + 快速上手完成登录、注册/邀请码、绑定、AI 对话和组件控制。

5. **C4 根文档收敛与最终回归（P2）**
   - 更新 `doc/README.md` 为历史归档页，`doc/user-manual.md` 对齐术语，README 文档索引加入本计划并确认「26 篇」仍与实际一致。
   - 最终验证：`cd frontend && npm run guard`、`npm run build`、`npm run budget`；若改了 `ImChannelService` 字面量则跑后端 `mvn -B -ntp test`（基线 691 项）。Playwright 针对登录/注册、密码规则、邀请码、组件状态、官方配置、订阅弹窗、后台组件/邀请码页在暖砂浅色、暖砂深色与 390px 移动端回归；失败写入均 mock，不实际发送 SMTP、注册用户或修改渠道配置。

## 六、完成标准

- 用户在任何入口看到的密码规则一致，并且与后端强校验一致；不存在「6 位通过前端、提交后失败」的体验。
- 前台/后台不再把系统说成固定三组件或 13/16 个后台页面；公开状态页与后台页都能覆盖当前 5 个组件。
- 注册开放、邀请码门禁、邀请码可用状态三件事在表单、后台页、站内文档里说法一致。
- 官方机器人页面、用户手册与能力文档都说明 5MB 上限、60 分钟被动窗口、默认本地频控与未支持能力；没有「已实测」越界表述。
- 26 篇站内文档逐页复核完成并有真实更新日期；旧 `doc/README.md` 不再是第二套当前事实；新守卫能拦住本次修复过的典型旧口径。
- 前端 `guard`、`build`、`budget` 通过，入口不超过 60KB；需要的后端基线保持 691 项通过（含可选 Redis 跳过），无页面错误与横向溢出。

## 七、C0–C2 实施记录（2026-12-17）

- **C0 已完成**：新增共享 `passwordPolicy.js`，登录页注册、`UserLogin`、个人中心改密统一为 8–64 位且同时含大小写字母和数字的前端校验与提示；删除登录页已失效的找回密码弹窗、状态与样式；新增 `check-copy-drift.mjs` 并纳入 `npm run guard`，当前覆盖页面源码 6 类旧口径。
- **C1 已完成**：新增共享 `componentStatus.js` 投影，登录页读取公开接口全部组件并展示当前 5 个组件及服务端新增未知键；登录弹窗删除硬编码三组件启停区，改为只读状态摘要、管理员「打开组件控制」入口并保留渠道登录区（用隔离夹具实测普通用户与管理员两种视图）；`useAdminNav` 删除未渲染的重复副标题字段，页面副标题仅由各页 `AdminPageHeader` 呈现。
- **C2 已完成**：官方机器人面板与管理后台 IM 接入页补齐可支持能力、5MB 单文件上限、默认 60 分钟被动窗口、本地默认主动频控、未支持能力与「最终以开放平台返回为准」；后端只更新渠道卡片三条描述字面量；邀请码页区分 `APP_REGISTRATION_ENABLED` 与 `REGISTRATION_REQUIRE_INVITE=true`，说明失效与次数规则；组件卡片显示「登录后自动启动 / 仅手动启动」并接入服务端 `actions.start/stop` 禁用提示，界面「人设」统一为「人格」；积分页统一余额/累计获得/累计消耗/明细术语，订阅页时长由套餐数据计算并补签到发放与购买约束说明，支付弹窗删除假设性在线通道措辞；同时统一产品名、侧栏「群聊」入口、帮助与文档菜单及邮箱/QQ 绑定说明。
- **验收实际结果**：
  - 前端 `npm run guard` 通过（含新增文案防漂移守卫）；`npm run build` 通过；`npm run budget` 通过，入口 **55.71KB / 60KB**（余量 4.29KB）。
  - 后端 `mvn -B -ntp test`：**691 项，0 失败，0 错误，1 项跳过**（可选真实 Redis 用例），耗时 13:29；定向 `ImChannelServiceTest` 11 项通过；`mvn -B -ntp package -DskipTests` 生成并运行了包含最新描述的后端 jar。
  - Edge + Playwright 只读验收：登录/注册（含 6 位弱密码前端拦截）、后台组件控制/邀请码/IM 官方区块、个人中心改密/官方机器人/积分/订阅升级与支付弹窗共 **86 项断言**；暖砂浅色、暖砂深色、390px 移动端无横向溢出、无 pageerror/console error。登录弹窗隔离夹具普通用户+管理员共 **28 项断言**。所有非 GET 请求均被测试夹具拦截，没有实际注册账号、修改密码、提交订单或改渠道配置。
  - `git diff --check` 无空白错误。
- **当轮未完成范围**：C3 的 26 篇站内文档逐页复核与文档守卫、C4 的根文档归档与最终全量文档验收。该两项在同日后续轮次完成，见第八节；第七节保留 C0–C2 当轮记录。

## 八、C3–C4 实施记录（2026-12-17）

- **C3 文档正文**：26 篇站内文档全部逐篇复核并写入 `updated: 2026-12-17`，没有只改日期凑数。计划列出的 14 篇重点重写：`getting-started/welcome`、`quick-start`、`system-config`；`guide/admin`、`account`、`ai-chat`、`messages`；`faq/components`、`messages-not-arriving`、`login-account`；`development/api-reference`、`architecture`、`deployment`、`troubleshooting-playbook`。为核实计费、订单与术语，同时大幅订正 `guide/ai-summary`、`credits`、`subscription` 与其余 FAQ；群类型、摘要设计、插件、队列与 RAG 设计稿按现行实现逐页修正。`tree.js` 中 17 页、三渠道、组件与 RAG 描述同步更新。
- **关键事实统一**：密码为 8–64 位且同时含大小写字母和数字；邀请码与注册总开关分开；邮箱验证码找回与管理员重置；初始管理员密码只写 `backend/data/initial-admin-password.txt` 且不写日志；三渠道与五组件、自动启动条件、DEGRADED/FAILED 语义；官方群 5MB、60 分钟被动窗口、本地默认频控与未接入能力；人工确认收款、月卡 `durationDays`、签到加成；后台 17 页与新配置工作台；Redis 共享黑名单及回退；管理接口实际前缀、逻辑归档与冷归档端点。**计费与失败分支以代码为准**：单条按需摘要、后台批量补摘要与群日报当前不扣用户积分；网页 AI 对话与选中消息分析取得结果后扣费且没有自动退款调用；网页 TTS 与官方群 TTS 先扣，明确异常分支尝试退回；超时或结果不明由管理员核对流水。管理员按比例退款实际扣回相应积分，余额不足时退款失败并整体回滚。
- **文档防漂移守卫**：新增 `frontend/scripts/check-docs-drift.mjs` 并接入 `npm run guard`，检查 26 篇与 `tree.js` 一一对应、frontmatter 必填字段与日期、正文不重复一级标题、站内 Markdown 链接目标真实 slug，以及旧密码、旧页面数、旧找回文案、旧管理员密码打印说法、旧三件套与 `component-status` 三键描述。忽略围栏代码块；确需保留旧口径的历史内容可用成对 `<!-- docs-guard: historical-start -->` 与 `<!-- docs-guard: historical-end -->` 标记排除。页面文案守卫 `check-copy-drift.mjs` 增加第 7 条，拦截用户界面旧「人设 / 智能体」。
- **复核时补齐的界面一致性**：剩余可见「人设匹配」统一为「人格匹配」，涉及 `AstrBotChat.vue`、`GroupTypeSelector.vue`、`useChatSelection.js`、`useAdminCreditsRule.js` 与专业分析标签兜底文案；AI 摘要指南同步说明。后台备份页与导览把默认目录改为代码实际的 `data/backups/`。`DocView.vue` 修复长表格、长行内代码在 390px 的横向溢出：正文与行内代码允许断行，表格保持单元格正常换行并改为内部横向滚动，桌面常规宽度表格仍铺满正文。
- **C4 根文档**：`doc/README.md` 标题与开头改为带 2026-12-17 日期的历史归档入口，旧正文保留用于追溯，不再自称当前技术事实；`doc/user-manual.md` 重写对齐三渠道、五组件、邀请注册、密码规则、邮箱找回、人工支付、积分与失败退费、官方机器人边界；根 `README.md` 更新当前状态、文档索引与本计划状态，确认站内仍为 26 篇。
- **最终验收实际结果**：
  - `npm run guard` 通过：源码文案 7 条规则，文档 26 篇 / 85 个站内链接 / frontmatter 与旧口径检查全部通过；`git diff --check` 通过。
  - `npm run build` 通过（864 modules），`npm run budget` 通过：入口 **55.71KB / 60KB**，余量 4.29KB。
  - Edge + Playwright 对站内 `/docs` 只读回归：索引 26 张卡片与统计一致、搜索「邀请码」命中 8 条、26 篇逐篇打开且正文与标题正常、85 个链接在浏览器解析后都指向有效 slug；默认 `data-skin=claude` 暖砂，切换深色实际得到 `theme-dark`；390×844 视口检查 26 篇无页面或正文横向溢出；无 pageerror / console error。非 GET 请求未执行。
  - 本轮只改文档、守卫、前端样式/文案，没有改 Java 后端；691 项后端基线沿用上一轮，不声明本轮重新运行后端全量测试。官方机器人真实群联调边界仍与已知短板清单一致，不因文档更新改为已实测。
