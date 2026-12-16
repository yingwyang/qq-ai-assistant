# QQ-Web 项目  Wiki

## 1. 项目概述

本项目是一个**AI聊天机器人系统**，包含三大核心组件：

| 组件 | 名称 | 功能描述 | 技术栈 |
|------|------|----------|--------|
| **统一管理平台** | qq-ai-assistant | 全栈 Web 应用，整合 NapCat、AstrBot、GPT-SoVITS，提供消息管理、用户认证、WebUI | Java Spring Boot + Vue.js |
| **核心框架** | AstrBot | 多平台AI聊天机器人，支持插件扩展、知识库、WebUI管理 | Python + WebUI (Vue) |
| **语音合成引擎** | GPT-SoVITS-v2pro | 少样本语音克隆与文本转语音系统 | Python + PyTorch |

---

## 2. 项目架构

### 2.1 整体架构图

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                        QQ-Web 项目                                         │
├──────────────────────────────────────────────────────────────────────────────┤
│                                                                              │
│  ┌──────────────────────────────────────────────────────────────────────┐    │
│  │                     qq-ai-assistant (统一管理平台)                    │    │
│  │                                                                      │    │
│  │  ┌─────────────────────────┐    ┌─────────────────────────────────┐ │    │
│  │  │      Vue.js 前端        │    │      Spring Boot 后端           │ │    │
│  │  │  (Vite + Vue Router)    │    │                               │ │    │
│  │  │                         │    │  ┌───────────────────────────┐ │ │    │
│  │  │  ┌───────────────────┐  │    │  │         Controller层       │ │ │    │
│  │  │  │   登录页面        │  │    │  │  Auth/Message/NapCat/AstrBot│ │ │    │
│  │  │  │   聊天界面        │  │    │  └──────────┬───────────────┘ │ │    │
│  │  │  │   消息管理        │  │    │             │                  │ │    │
│  │  │  │   系统管理        │  │    │  ┌──────────▼───────────────┐ │ │    │
│  │  │  │   管理后台        │  │    │  │         Service层        │ │ │    │
│  │  │  └──────────┬────────┘  │    │  │  Message/NapCat/AstrBot  │ │ │    │
│  │  │             │           │    │  │  GptSovits/FileStorage   │ │ │    │
│  │  │    WebSocket │          │    │  └──────────┬───────────────┘ │ │    │
│  │  └─────────────┼───────────┘    │             │                  │ │    │
│  │                │                │  ┌──────────▼───────────────┐ │ │    │
│  │                │                │  │         Repository层     │ │ │    │
│  │                │                │  │  JPA + H2/SQLite/MySQL  │ │ │    │
│  │                │                │  └──────────┬───────────────┘ │ │    │
│  │                │                │             │                  │ │    │
│  │                ▼                │  ┌──────────▼───────────────┐ │ │    │
│  │           REST API              │  │         Entity层         │ │ │    │
│  │                │                │  │  User/Message/Group/File │ │ │    │
│  │                │                │  └───────────────────────────┘ │ │    │
│  │                │                │                                │ │    │
│  │                │                │  ┌───────────────────────────┐ │ │    │
│  │                │                │  │     WebSocket 通信        │ │ │    │
│  │                │                │  │  NapCat ↔ Frontend       │ │ │    │
│  │                │                │  └───────────────────────────┘ │ │    │
│  └────────────────┼──────────────────────────────────────────────────┘ │    │
│                   │                                                     │    │
│          ┌────────┴────────┐                                            │    │
│          ▼                 ▼                                            │    │
│  ┌─────────────────┐  ┌───────────────────────────────────────┐        │    │
│  │   AstrBot 框架   │  │        GPT-SoVITS 语音合成引擎       │        │    │
│  │                 │  │                                       │        │    │
│  │  ┌─────────────┐ │  │  ┌───────────────────────────────┐   │        │    │
│  │  │  WebUI      │ │  │  │     WebUI (Gradio)            │   │        │    │
│  │  │  Plugin Sys │ │  │  │                              │   │        │    │
│  │  │  Knowledge  │ │  │  └───────────┬─────────────────┘   │        │    │
│  │  │  LLM Provider│ │  │             │                    │        │    │
│  │  └─────────────┘ │  │  ┌───────────▼─────────────────┐   │        │    │
│  └────────┬────────┘  │  │     API Server               │   │        │    │
│           │           │  │   (FastAPI + Uvicorn)        │   │        │    │
│           │           │  └───────────┬─────────────────┘   │        │    │
│           │           │             │                    │        │    │
│           │           │  ┌───────────▼─────────────────┐   │        │    │
│           │           │  │    GPT-SoVITS 模型          │   │        │    │
│           │           │  │  (S1 + S2 + Vocoder)       │   │        │    │
│           │           │  └─────────────────────────────┘   │        │    │
│           │           └───────────────────────────────────────┘        │    │
│           │                                                             │    │
│           ▼                                                             │    │
│  ┌───────────────────────┐                                             │    │
│  │      NapCat (QQ协议)  │                                             │    │
│  │   (WebSocket/Webhook)│                                             │    │
│  └───────────────────────┘                                             │    │
│                                                                              │
└──────────────────────────────────────────────────────────────────────────────┘
```

### 2.2 目录结构

```
qq-web/
├── qq-ai-assistant/                      # 统一管理平台
│   ├── backend/                          # Spring Boot 后端
│   │   ├── src/main/java/com/qqai/
│   │   │   ├── Application.java          # 启动类
│   │   │   ├── common/                   # 通用工具
│   │   │   │   ├── AvatarResolver.java   # 头像解析
│   │   │   │   ├── ProcessManager.java  # 子进程管理
│   │   │   │   ├── RateLimiterService.java # 限流
│   │   │   │   └── SecurityHelper.java  # 安全辅助
│   │   │   ├── config/                   # 配置类
│   │   │   │   ├── SecurityConfig.java
│   │   │   │   ├── CorsConfig.java
│   │   │   │   ├── MinioConfig.java
│   │   │   │   ├── RabbitMQConfig.java
│   │   │   │   ├── GlobalExceptionHandler.java # 全局异常处理
│   │   │   │   ├── TraceIdFilter.java   # 链路追踪
│   │   │   │   └── ...
│   │   │   ├── consumer/                 # MQ 消费者
│   │   │   │   ├── AiAnalysisConsumer.java
│   │   │   │   ├── MediaDownloadConsumer.java
│   │   │   │   ├── VoiceTranscodeConsumer.java
│   │   │   │   └── BroadcastConsumer.java
│   │   │   ├── controller/               # REST API 控制器
│   │   │   │   ├── AuthController.java
│   │   │   │   ├── MessageController.java
│   │   │   │   ├── CreditsController.java        # 积分
│   │   │   │   ├── SubscriptionsController.java   # 订阅
│   │   │   │   ├── AstrBotController.java
│   │   │   │   ├── SystemController.java
│   │   │   │   ├── DashboardController.java
│   │   │   │   ├── PersonaController.java
│   │   │   │   ├── AdminController.java
│   │   │   │   ├── AdminCreditsController.java    # 管理-积分
│   │   │   │   ├── AdminOrdersController.java     # 管理-订单
│   │   │   │   ├── BackupController.java
│   │   │   │   ├── ConfigController.java
│   │   │   │   ├── LogController.java
│   │   │   │   ├── GroupController.java
│   │   │   │   ├── UserProfileController.java
│   │   │   │   ├── UserSettingsController.java
│   │   │   │   └── ...
│   │   │   ├── service/                  # 业务逻辑层
│   │   │   │   ├── MessageService.java
│   │   │   │   ├── NapCatService.java
│   │   │   │   ├── AstrBotService.java
│   │   │   │   ├── GptSovitsService.java
│   │   │   │   ├── CreditService.java      # 积分核心
│   │   │   │   ├── SubscriptionService.java # 订阅+月卡
│   │   │   │   ├── SubscriptionExpireScheduler.java # 过期扫描
│   │   │   │   ├── CreditRuleService.java   # 积分规则
│   │   │   │   ├── FileStorageService.java
│   │   │   │   ├── MediaDownloadService.java
│   │   │   │   ├── MessageParserService.java
│   │   │   │   ├── MessageQueueService.java
│   │   │   │   └── ...
│   │   │   ├── entity/                   # JPA 实体
│   │   │   │   ├── Message.java
│   │   │   │   ├── User.java
│   │   │   │   ├── UserCredit.java         # 积分账户
│   │   │   │   ├── CreditTransaction.java  # 积分流水
│   │   │   │   ├── CreditRule.java         # 积分规则
│   │   │   │   ├── SubscriptionOrder.java  # 订阅订单
│   │   │   │   ├── SignInRecord.java       # 签到记录
│   │   │   │   ├── MonthlyBonusRecord.java # 月度奖励
│   │   │   │   ├── Group.java
│   │   │   │   ├── FileRecord.java
│   │   │   │   ├── UserSettings.java
│   │   │   │   └── ...
│   │   │   ├── repository/               # 数据访问层
│   │   │   ├── security/                 # JWT 认证
│   │   │   ├── websocket/                # WebSocket 模块
│   │   │   ├── plugin/                   # Groovy 插件系统
│   │   │   ├── exception/                # 异常体系
│   │   │   └── dto/                      # 数据传输对象
│   │   ├── src/main/resources/
│   │   │   ├── application.yml.example   # 配置示例
│   │   │   ├── db/migration/             # Flyway 迁移脚本
│   │   │   ├── init-mysql*.sql           # 数据库初始化脚本
│   │   │   └── prompts.yml               # AI 提示词模板
│   │   ├── plugins/                      # Groovy 插件脚本
│   │   │   ├── AutoLinkPlugin.groovy
│   │   │   ├── MarkdownCleanerPlugin.groovy
│   │   │   ├── SummaryCardPlugin.groovy
│   │   │   └── TocMarkerPlugin.groovy
│   │   ├── scripts/                      # Python 脚本
│   │   │   └── convert_silk_to_mp3.py    # SILK 转 MP3
│   │   └── pom.xml
│   ├── frontend/                         # Vue.js 前端
│   │   ├── src/
│   │   │   ├── main.js                   # 入口文件
│   │   │   ├── App.vue                   # 根组件
│   │   │   ├── router/index.js           # 路由配置
│   │   │   ├── services/api.js           # API 服务封装
│   │   │   ├── composables/              # 组合式函数
│   │   │   │   ├── useMessageWebSocket.js
│   │   │   │   ├── useAdminOrders.js      # 管理-订单
│   │   │   │   ├── useCreditsDashboard.js # 积分仪表盘
│   │   │   │   ├── useComponentControl.js # 组件控制
│   │   │   │   └── ...
│   │   │   ├── views/                    # 页面视图
│   │   │   │   ├── LoginPage.vue
│   │   │   │   ├── HomeView.vue
│   │   │   │   ├── UserCenter.vue        # 个人中心（积分/订阅）
│   │   │   │   ├── AdminView.vue         # 管理后台
│   │   │   │   └── DocView.vue           # 文档
│   │   │   ├── views/admin/              # 管理子页
│   │   │   │   ├── AdminDashboard.vue
│   │   │   │   ├── AdminOrders.vue
│   │   │   │   ├── AdminTransactions.vue
│   │   │   │   ├── AdminCreditsUsers.vue
│   │   │   │   └── ...
│   │   │   ├── components/               # UI 组件
│   │   │   │   ├── Sidebar.vue
│   │   │   │   ├── ChatInterface.vue
│   │   │   │   ├── MessageContent.vue
│   │   │   │   ├── AstrBotChat.vue
│   │   │   │   ├── PersonaManager.vue
│   │   │   │   ├── credits/
│   │   │   │   │   ├── CreditsDashboard.vue
│   │   │   │   │   └── SubscriptionDashboard.vue
│   │   │   │   └── ...
│   │   │   ├── docs/                     # 前端内置文档 (Markdown)
│   │   │   └── utils/                    # 工具函数
│   │   ├── public/                       # 静态资源
│   │   └── package.json
│   ├── doc/                              # 项目文档
│   │   ├── CODE_WIKI.md                  # 代码百科（本文件）
│   │   ├── README.md                     # 项目说明
│   │   └── user-manual.md                # 用户手册
│   ├── .env.example                      # 环境变量示例
│   ├── docker-compose.yml                # Docker 部署编排
│   └── .gitignore
│
├── Astrbot/                              # AstrBot AI 机器人框架
├── GPT-SoVITS-v2pro-20250604-nvidia50/   # GPT-SoVITS 语音合成引擎
├── .trae/                                # TRAE 开发环境配置
└── .idea/                                # IntelliJ IDEA 配置
```

---

## 3. qq-ai-assistant 统一管理平台

### 3.1 后端架构

#### 3.1.1 技术栈

| 组件 | 版本 | 用途 |
|------|------|------|
| Java | 17 | 运行时 |
| Spring Boot | 3.2.0 | 应用框架 |
| Spring Security | - | 安全认证 |
| Spring Data JPA | - | 数据访问 |
| MySQL / H2 / SQLite | - | 数据库 |
| MinIO | - | 对象存储 |
| JJWT | 0.12.3 | JWT 令牌 |
| Groovy | 3.0.22 | 脚本插件引擎 |
| Caffeine | - | 本地缓存 |

#### 3.1.2 Controller 层

**[AuthController.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/AuthController.java)** - 用户认证

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/auth/login` | POST | 用户登录 |
| `/api/auth/register` | POST | 用户注册 |
| `/api/auth/me` | GET | 获取当前用户信息 |
| `/api/auth/change-password` | POST | 修改密码 |
| `/api/auth/logout` | POST | 退出登录 |

**[UserDashboardController](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/UserDashboardController.java)** - 用户仪表盘

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/user/dashboard/overview` | GET | 用户积分概览 |
| `/api/user/dashboard/trend` | GET | 积分消耗趋势 |
| `/api/user/dashboard/rank` | GET | 用户使用排行 |

**[CreditsController](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/CreditsController.java)** - 积分系统

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/credits/balance` | GET | 查询当前积分余额 |
| `/api/credits/sign-in` | POST | 每日签到领积分 |
| `/api/credits/transactions` | GET | 积分流水列表 |
| `/api/credits/trend` | GET | 积分趋势数据 |

**[SubscriptionsController](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/SubscriptionsController.java)** - 订阅月卡

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/subscriptions/plans` | GET | 获取套餐列表 |
| `/api/subscriptions/order` | POST | 创建订阅订单 |
| `/api/subscriptions/pay/{orderNo}` | POST | 确认支付 |
| `/api/subscriptions/refund/{orderNo}` | POST | 申请退款 |
| `/api/subscriptions/dispute` | POST | 提交纠纷 |

**[AdminCreditsController](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/AdminCreditsController.java)** - 管理端积分

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/admin/credits/rules` | GET/PUT | 查看/修改积分规则 |
| `/api/admin/credits/users` | GET | 用户积分列表 |
| `/api/admin/credits/adjust` | POST | 管理员调账 |

**[AdminOrdersController](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/AdminOrdersController.java)** - 管理端订单

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/admin/orders` | GET | 订单列表 |
| `/api/admin/orders/{orderNo}/approve` | POST | 批准退款 |
| `/api/admin/orders/{orderNo}/reject` | POST | 拒绝退款 |
| `/api/admin/orders/refundable` | GET | 可退款订单查询 |

**[MessageController.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/controller/MessageController.java)** - 消息管理

| 端点 | 方法 | 功能 |
|------|------|------|
| `/api/messages` | POST | 创建消息 |
| `/api/messages/group/{groupId}` | GET | 获取群消息 |
| `/api/messages/group/{groupId}/paged` | GET | 分页获取群消息 |
| `/api/messages/group/{groupId}/since` | GET | 获取指定ID之后的消息 |
| `/api/messages/group/{groupId}/members` | GET | 获取群成员列表 |
| `/api/messages/upload` | POST | 上传文件 |
| `/api/messages/send-with-file` | POST | 发送带文件的消息 |
| `/api/messages/file/{fileId}` | GET/DELETE | 文件操作 |
| `/api/messages/{messageId}` | DELETE | 删除单条消息 |
| `/api/messages/delete-batch` | POST | 批量删除消息 |
| `/api/messages/group/{groupId}/delete-by-types` | POST | 按类型删除消息 |
| `/api/messages/purge-media` | POST | 清理媒体文件 |
| `/api/messages/media-files` | GET | 列出媒体文件 |
| `/api/messages/delete-media-files` | POST | 删除媒体文件 |
| `/api/messages/archive` | POST | 手动触发归档 |
| `/api/messages/recent-groups` | GET | 获取最近群聊列表（含未读数） |
| `/api/messages/read/{groupId}` | GET | 读取该群已读状态与「上次看到」锚点（lastSeenMessageId/lastSeenRecvMs） |
| `/api/messages/read/{groupId}` | POST | 标记群聊已读，body 可带 `{lastSeenMessageId,lastSeenRecvMs}` 锚点，缺失则回退到群尾 |
| `/api/messages/seen/{groupId}` | POST | 只更新 `last_read_time`（清侧栏红点），不动「上次看到」锚点；单条 UPDATE 避免与 markGroupAsRead 竞态 |
| `/api/messages/unread/{groupId}` | GET | 统计「上次看到」之后的消息数，供浮条 `↑ 有 N 条信息未看` 使用 |
| `/api/messages/unread/{groupId}` | GET | 统计「上次看到」锚点之后还有多少条未看（可选 `selfQq` 限定账号），供浮条显示 `↑ 有 N 条信息未看` |
| `/api/messages/read-all` | POST | 全部标为已读 |
| `/api/messages/pin/{groupId}` | POST | 置顶 / 取消置顶群聊，body `{ownerQq?,pinned?}`（pinned 缺省 true），返回 `{groupId,ownerQq,pinned,pinnedAt}` |
| `/api/admin/media-duration/backfill` | POST | 手动补历史音视频时长（ADMIN），返回 `{scanned,updated,failed,remaining}` |

**其他 Controller**：

| Controller | 功能 |
|------------|------|
| `NapCatWebhookController` | 接收 NapCat Webhook 消息推送 |
| `RootWebhookController` | 处理 Webhook 消息（媒体下载、转换） |
| `AstrBotController` | AstrBot API 代理（AI对话/模型切换） |
| `SystemController` | 系统组件控制（启动/停止各服务） |
| `DashboardController` | 仪表盘统计数据（管理端） |
| `UserDashboardController` | 用户仪表盘（积分/用量统计） |
| `PersonaController` | 人设管理 |
| `CreditsController` | 积分查询/签到/流水/趋势 |
| `SubscriptionsController` | 月卡订阅购买/退款/纠纷 |
| `GroupController` | 群类型识别与配置 |
| `AdminController` | 管理员功能（用户管理） |
| `AdminCreditsController` | 管理员积分调账/规则管理 |
| `AdminOrdersController` | 管理员订单审批/退款 |
| `BackupController` | 数据备份与恢复 |
| `ConfigController` | 系统配置管理 |
| `LogController` | 审计日志查看 |
| `AvatarController` | 头像上传 |

#### 3.1.3 Service 层

**[MessageService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MessageService.java)** - 消息核心业务

| 方法 | 功能 |
|------|------|
| `saveMessage()` | 保存消息并触发异步处理 |
| `processMessageAsync()` | 异步处理消息（调用 AstrBot 总结） |
| `getMessagesByGroupIdAndUserQqList()` | 获取指定群和用户的消息 |
| `getGroupMemberNicknames()` | 获取群成员昵称映射 |
| `getRecentGroupsForUser()` | 获取用户最近群聊（含未读数） |
| `deleteMessage()` | 软删除单条消息 |
| `deleteMessagesByIds()` | 批量软删除消息 |
| `deleteMessagesByGroupAndTypes()` | 按群和类型批量删除 |
| `markGroupAsRead()` | 标记群聊已读（写时间与「上次看到」锚点，锚点缺失/≤0 回退群尾 MAX(id)/MAX(serverRecvMs)） |
| `getGroupReadState()` | 读取已读状态与锚点，供前端定位「上次看到」分隔线 |
| `markGroupSeen()` | 进群/停在底部时只推进已读时间（清红点），不碰锚点 |
| `countUnreadAfterAnchor()` | 按锚点统计未读数，锚点缺失时回退 `lastReadTime` |
| `countUnreadAfterAnchor()` | 统计锚点之后的未看消息数（selfQq 为空则跨账号；无锚点返回 0），供浮条文案与「不误清未读」判断 |
| `markAllAsRead()` | 全部标为已读 |
| `applyPinsAndSort()` | 给群列表补 `pinned/pinnedAt` 并按「置顶优先 → 置顶时间倒序 → 最后消息时间倒序」排序（groupPinService 为空时退化为纯时间排序） |

**[NapCatService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/NapCatService.java)** - NapCat 协议交互

| 方法 | 功能 |
|------|------|
| `getLoginQrCode()` | 获取登录二维码 |
| `checkLoginStatus()` | 检查登录状态 |
| `startNapCat()` | 启动 NapCat |
| `stopNapCat()` | 停止 NapCat |
| `getGroupMemberList()` | 获取群成员列表 |
| `getGroupMemberInfo()` | 获取单个群成员信息 |
| `getGroupList()` | 获取群列表 |
| `getForwardMsg()` | 获取合并转发消息详情 |
| `normalizeForwardMessages()` | 标准化转发消息格式 |

**[AstrBotService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/AstrBotService.java)** - AstrBot 交互

| 方法 | 功能 |
|------|------|
| `summarizeMessage()` | 调用 AstrBot 总结消息 |
| `startAstrBot()` | 启动 AstrBot |
| `stopAstrBot()` | 停止 AstrBot |

**[GptSovitsService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/GptSovitsService.java)** - 语音合成服务

**[FileStorageService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/FileStorageService.java)** - 文件存储管理

**[FilePurgeService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/FilePurgeService.java)** - 文件清理服务（按类型清理 / 列表筛选排序 / 按 id 删除 / **按年龄清理**；头像目录保护、引用消息软删除、审计留痕）

**[MediaRetentionSettingsService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MediaRetentionSettingsService.java)** - 媒体保留策略运行时设置（`file.retention.enabled` / `days`，**默认关闭**，落盘 `data/application-override.properties`）

**[MediaRetentionScheduler.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/config/MediaRetentionScheduler.java)** - 媒体保留策略定时任务（默认每天 4:00，`file.retention.cron`；开关关闭时连目录扫描都不做）

**[MediaDurationService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MediaDurationService.java)** - 音视频时长探测（ffprobe 读 `format=duration`，5s 超时；`resolveLocalFile()` 只认 `/images/` 前缀并做 `..` 穿越校验；探测命令按 `ffmpeg.probe-path` → ffmpeg 同目录 `ffprobe.exe` → PATH 顺序解析）

**[MediaDurationBackfill.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MediaDurationBackfill.java)** - 历史音视频时长回填定时任务（启动 45s 后首跑，之后每 6 小时；按批 200 条扫 `media_duration IS NULL` 的 VOICE/VIDEO/AUDIO，单条失败不中断）

**[MessageBroadcastService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MessageBroadcastService.java)** - WebSocket 消息广播（Redis Pub/Sub 优先、跨实例；Redis 关闭/失败回退 RabbitMQ Fanout；`WebSocketBroadcastRelay` 负责信封与订阅投递）

**[GroupPinService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/GroupPinService.java)** - 群聊置顶（按「用户 + 群 + ownerQq」持久化到 `group_pins`；重复置顶保留原 `pinned_at` 保持顺序稳定；官方群 ownerQq 存 AppID）

**[MessageArchiveService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/service/MessageArchiveService.java)** - 消息归档服务

#### 3.1.4 Entity 层

**[Message.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/entity/Message.java)** - 消息实体

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | Long | 主键 |
| `messageId` | String | QQ 消息唯一 ID |
| `groupId` | String | 群号 |
| `groupName` | String | 群名称 |
| `userQq` | String | 发送者 QQ |
| `userNickname` | String | 发送者昵称 |
| `messageType` | MessageType | 消息类型（TEXT/IMAGE/VIDEO/AUDIO/FILE/VOICE/AT/REPLY/FORWARD/FACE/APP）。注意 **APP 是一个大类**：小程序卡片与 QQ 红包共用它，前端靠 `miniAppContent` 里的 `app`/`view`/`prompt` 区分 |
| `content` | String | 文本内容或文件描述 |
| `fileId` | String | 关联文件 ID |
| `atQq` | String | @ 的用户 QQ |
| `replyToMessageId` | Long | 回复的消息 ID |
| `aiSummary` | String | AI 总结内容 |
| `sendTime` | LocalDateTime | 发送时间 |
| `serverRecvMs` | Long | 服务端接收毫秒时间戳 |
| `archived` | boolean | 是否已归档 |
| `deleted` | boolean | 是否已软删除 |
| `processed` | boolean | 是否已处理 |
| `isSelfMessage` | boolean | 是否是登录账号发送 |
| `selfQq` | String | 接收消息的机器人 QQ |

**其他 Entity**：

| Entity | 说明 |
|--------|------|
| `User` | 用户实体（用户名、密码、角色、昵称、头像、积分余额 tier） |
| `Group` | 群聊实体（群号、群名、所属 QQ、头像、群类型） |
| `FileRecord` | 文件记录（文件 ID、路径、类型、上传者） |
| `GroupReadState` | 群聊已读状态（用户 ID、群 ID、最后已读时间、上次看到的消息 ID 与接收时间锚点）；`touchReadTime` 单条 UPDATE 只改读时间 |
| `GroupPin` | 群聊置顶（用户 ID、群 ID、ownerQq、置顶时间；唯一键 user_id+group_id+owner_qq） |
| `UserQqBinding` | 用户 QQ 绑定关系（可多个 QQ 号绑定） |
| `UserSettings` | 用户 AI 设置（API Key、模型列表、提供商配置） |
| `AstrBotConversation` | AstrBot 对话会话记录 |
| `AstrBotMessage` | AstrBot 对话消息记录 |
| **`UserCredit`** | **用户积分账户**（余额、tier、过期时间） |
| **`CreditTransaction`** | **积分流水**（收入/支出、关联订单、描述） |
| **`CreditRule`** | **积分规则**（消费系数、tier 折扣、阶梯折扣） |
| **`SubscriptionOrder`** | **订阅订单**（月卡档位、有效期、支付状态） |
| **`SignInRecord`** | **签到记录**（连续天数、奖励积分） |
| **`MonthlyBonusRecord`** | **月度奖励记录**（月卡每日额外积分，随签到发放，幂等防重） |
| `AuditLog` | 审计日志（管理员操作记录） |

#### 3.1.5 安全模块

**[JwtUtil.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/security/JwtUtil.java)** - JWT 工具类

| 方法 | 功能 |
|------|------|
| `generateToken()` | 生成 JWT 令牌 |
| `validateToken()` | 验证令牌有效性 |
| `getUsernameFromToken()` | 从令牌提取用户名 |
| `getJtiFromToken()` | 从令牌提取 JTI |

**[TokenBlacklistService.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/security/TokenBlacklistService.java)** - 令牌黑名单服务（基于 Caffeine 缓存）

**[JwtAuthenticationFilter.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/security/JwtAuthenticationFilter.java)** - JWT 认证过滤器

#### 3.1.6 WebSocket 模块

**[FrontendMessageWebSocketHandler.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/websocket/FrontendMessageWebSocketHandler.java)** - 前端消息推送

**[NapCatWebSocketHandler.java](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/java/com/qqai/websocket/NapCatWebSocketHandler.java)** - NapCat 消息接收

#### 3.1.7 配置文件

**[application.yml](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/resources/application.yml)** - 核心配置

| 配置节 | 关键字段 | 默认值 |
|--------|----------|--------|
| `spring.datasource` | MySQL 连接配置 | localhost:3306/qq_chat |
| `server.port` | 服务端口 | 8081 |
| `astrbot` | AstrBot API 地址和 Token | http://localhost:6185 |
| `napcat` | NapCat API 地址和 Token | http://localhost:6100 |
| `gpt-sovits` | GPT-SoVITS API 配置 | http://localhost:8000 |
| `minio` | MinIO 对象存储配置 | http://localhost:9000 |
| `jwt` | JWT 密钥和过期时间 | 86400000ms |
| `app.registration` | 注册开关和限流 | enabled=true |

#### 3.1.8 积分与订阅系统

#### 3.1.8.1 积分体系

**积分计算流程**：
```
消息发送 → 判定优先级:
  1. 管理员免费（扣0）
  2. 月度免费配额（每月 5000 免费额度）
  3. 每日封顶（每日最多扣 10000）
  4. 实际扣费:
     基础消耗 = 模型费率 × token 数
     实际扣费 = ceil(基础消耗 × 超额倍数 × tier折扣 × 阶梯折扣)
```

**Service**:
- `CreditService` — 核心积分操作（扣费/退费/余额查询）
- `CreditRuleService` — 积分规则管理

**积分流水枚举** (`CreditTransactionType`):
`AI_CHAT` / `TTS` / `IMAGE_GENERATE` / `GROUP_ANALYSIS` / `SIGN_IN` / `MONTHLY_BONUS` / `DIRECT_PURCHASE` / `ADMIN_ADJUST` / `REFUND` 等

**积分 tier** (`SubscriptionTier`):
| 层级 | 说明 | 折扣 |
|------|------|------|
| `FREE` | 免费版 | 无折扣 |
| `SMALL_MONTH_CARD` | 小月卡（¥30） | 低折扣 |
| `LARGE_MONTH_CARD` | 大月卡（¥68） | 中折扣 |
| `ALL` | 同时持有大小月卡 | 全功能 |

#### 3.1.8.2 月卡订阅体系

**订阅规则**：
| 规则 | 说明 |
|------|------|
| 同档位不可重复购买 | 下单时直接拦截 |
| 大小月卡同时持有 | tier 显示为 `ALL`，有效期取最远 |
| 升级（小→大） | 叠加剩余天数 + 30 天 |
| 降级（大→小） | 保持大月卡 tier 和有效期 |
| 过期自动降级 | 每日 02:00 扫描 → FREE |
| 退款按比例 | 回退积分 + 有效期 |

**Service**:
- `SubscriptionService` — 订单创建/支付/退款
- `SubscriptionExpireScheduler` — 定时扫描过期月卡
- `OrderNoGenerator` — 订单号生成

**订单状态** (`OrderStatus`):
`PENDING` / `PAID` / `CANCELLED` / `REFUNDED` / `DISPUTED`

### 3.1.9 插件系统

Groovy 插件目录：`backend/plugins/`

| 插件 | 功能 |
|------|------|
| `AutoLinkPlugin.groovy` | 自动链接生成 |
| `MarkdownCleanerPlugin.groovy` | Markdown 内容清洗 |
| `SummaryCardPlugin.groovy` | 总结卡片生成 |
| `TocMarkerPlugin.groovy` | 目录标记 |

### 3.2 前端架构

#### 3.2.1 技术栈

| 组件 | 版本 | 用途 |
|------|------|------|
| Vue | 3.5.30 | 前端框架 |
| Vue Router | 4.6.4 | 路由管理 |
| Vite | 8.0.1 | 构建工具 |
| Markdown-It | 14.1.0 | Markdown 渲染 |
| DOMPurify | 3.1.6 | HTML 净化 |

#### 3.2.2 路由配置

**[router/index.js](file:///d:/ai/Documents/qq-web/qq-ai-assistant/frontend/src/router/index.js)**

| 路径 | 组件 | 权限 |
|------|------|------|
| `/login` | LoginPage.vue | 公开 |
| `/` | HomeView.vue | 需登录 |
| `/admin` | AdminView.vue | 需管理员 |

#### 3.2.3 API 服务封装

**[services/api.js](file:///d:/ai/Documents/qq-web/qq-ai-assistant/frontend/src/services/api.js)**

| API 模块 | 功能 |
|----------|------|
| `messageApi` | 消息相关 API |
| `systemApi` | 系统控制 API |
| `astrBotApi` | AstrBot 交互 API |
| `userApi` | 用户相关 API |
| `dashboardApi` | 仪表盘 API |
| `personaApi` | 人设管理 API |
| `authApi` | 认证相关 API |
| `adminApi` | 管理员 API |

#### 3.2.4 页面视图

| 视图 | 功能 |
|------|------|
| `LoginPage.vue` | 用户登录页面 |
| `HomeView.vue` | 主页面（侧边栏 + 聊天界面）；侧栏外壳 `.sidebar-shell` 承载可拖拽宽度（200–480px，localStorage `home_sidebar_width`，双击复位 240px，折叠时 60px） |
| `AdminView.vue` | 管理员后台 |

#### 3.2.5 UI 组件

| 组件 | 功能 |
|------|------|
| `Sidebar.vue` | 侧边栏（群聊列表、置顶按钮与右键置顶、分组折叠、宽度由外层 shell 控制） |
| `ChatInterface.vue` | 聊天主界面 |
| `MessageContent.vue` | 消息内容渲染 |
| `AstrBotChat.vue` | AstrBot AI 聊天组件 |
| `ModelPicker.vue` | AstrBot 聊天的自定义模型选择器：按提供商分组、搜索/过滤、键盘导航、缺省模型提示与可读性主题令牌 |
| `PersonaManager.vue` | 人设管理组件 |
| `AdminDashboard.vue` | 管理后台仪表盘 |
| `LoginModal.vue` | 登录弹窗 |
| `UserLogin.vue` | 用户登录表单 |
| `UserProfile.vue` | 用户资料编辑 |
| `RichTextRenderer.vue` | 富文本渲染器 |
| `ConfirmDialog.vue` | 确认对话框（`showConfirm()`；`role=alertdialog`、Esc 关闭、焦点进入/归还） |
| `common/StatePanel.vue` | 列表页统一状态面板：`loading` / `empty` / `error` 三态，错误态可挂「重试」CTA |
| `credits/PaymentDialog.vue` | 支付确认弹窗（按钮驱动、无二维码；协议门禁 + 下单结果态） |
| `Toast.vue` | 提示消息组件 |
| `ImagePreview.vue` | 全站唯一图片浏览弹窗（共享 lightbox）：ESC/←→ 切换、缩放 50%~500%、放大后拖拽平移、加载失败重试 |

#### 3.2.6.1 前端验收脚本（`frontend/scripts/`）

| 脚本 | 校验内容 |
|------|----------|
| `check-admin-shell.mjs` | 管理后台 16 页可开、深链接、按需加载、无原生 confirm（18 项） |
| `check-admin-dark-theme.mjs` | 管理后台 14 页暗色主题真实计算样式对比度扫描 |
| `check-admin-last-admin.mjs` | 「最后一位可用管理员」守卫（网络拦截伪造响应，16 项） |
| `e2e-admin-export.mjs` | 四类导出（含资金流水 CSV/JSON，26 项） |
| `check-payment-flow.mjs` | 支付链路按钮化：弹窗/协议门禁/请求体/第二步订单号，且无二维码（18 项） |
| `check-security-hardening.mjs` | 二维码接口鉴权边界（匿名 401）、越权 403、状态接口公开；**普通用户断言随机器人登录状态分支**：未登录→可拉（200）、已登录→403 换号守卫（13 项） |
| `check-dashboard-charts.mjs` | 懒加载 echarts 后三个图表页仍渲染 canvas（6 项） |
| `check-dialog-a11y.mjs` | 共享弹窗 role/aria/焦点/ Esc（8 项） |
| `check-error-state.mjs` | 列表页错误态与「重试」（拦截接口伪造 500，4 项） |
| `check-shared-states.mjs` | 列表页必须使用 StatePanel、旧状态 class 零残留 |
| `check-no-native-dialogs.mjs` | 前端禁止 `window.confirm/alert/prompt` |
| `check-overlay-containment.mjs` | 浮层不溢出容器（含暗色与窄屏） |
| `check-bundle-budget.mjs` | 入口 chunk 体积硬断言（`npm run budget`，≤56 kB；入口取自 dist/index.html 的 module script） |
| `e2e-forward-to-group.mjs` | AstrBot 模块转发到群聊链路；`POST /api/groups/*/send` 被拦截 mock，**不真发群消息** |
| `e2e-all.mjs` | 一站式验收：现签 JWT → 预检 8081/5173 → 串行跑上列全部浏览器脚本 → 汇总（`npm run e2e`，11/11） |
| `lib/mint-jwt.mjs` | 等价于后端 `JwtUtil#generateToken` 的令牌签发（从 `.env` 取密钥、查库取 uid/tv，6 小时有效），供 e2e 复用 |
| `check-image-preview-zoom.mjs` | 图片浏览缩放：放大/缩小/复位、滚轮、快捷键、拖拽平移、上下限禁用态、ESC 只关最上层（21 项） |
| `check-redpacket-message.mjs` | 红包消息渲染：红包卡片形态与祝福语、不可点击/不可聚焦、小程序文案含「红包」不被误判（10 项；拦消息接口喂合成卡片，不写库） |

#### 3.2.6 组合式函数

| 文件 | 功能 |
|------|------|
| `useMessageWebSocket.js` | WebSocket 消息监听 |
| `useAdminDashboard.js` | 管理后台数据获取 |
| `useResponsive.js` | 响应式布局 |

### 3.3 数据流

#### 消息接收流程

```
NapCat Webhook → RootWebhookController → MessageService.saveMessage()
                                               │
                                               ├─→ 持久化到数据库
                                               ├─→ MessageBroadcastService → WebSocket → 前端
                                               └─→ @Async processMessageAsync() → AstrBotService.summarizeMessage()
                                                                                    │
                                                                                    └─→ 更新消息的 aiSummary 字段
```

#### 消息读取流程

```
前端请求 → MessageController.getMessagesByGroupId() → MessageService.getMessagesByGroupIdAndUserQqList()
                                                              │
                                                              └─→ MessageRepository → 返回消息列表
```

#### 用户认证流程

```
登录请求 → AuthController.login() → UserRepository.findByUsername()
                                            │
                                            ├─→ PasswordEncoder.matches() 验证密码
                                            ├─→ 更新 lastLoginTime
                                            └─→ JwtUtil.generateToken() → 返回 JWT 令牌
```

---

## 4. AstrBot 框架详解

### 4.1 核心配置

#### cmd_config.json

主要配置项说明（参考 [cmd_config.json](file:///d:/ai/Documents/qq-web/Astrbot/data/cmd_config.json)）：

| 配置节 | 说明 | 关键字段 |
|--------|------|----------|
| `platform_settings` | 平台通用设置 | 限流、白名单、分段回复 |
| `provider_sources` | LLM 服务商配置 | API Base、Key、超时时间 |
| `provider` | 模型配置 | 模型ID、模态支持、启用状态 |
| `provider_settings` | 推理设置 | 默认模型、唤醒词、知识库配置 |
| `dashboard` | WebUI 配置 | 端口、用户名、密码、JWT密钥 |
| `content_safety` | 内容安全 | 关键词过滤、百度AI审核 |
| `wake_prefix` | 唤醒词 | 触发机器人的前缀 |

**当前配置要点**:
- 默认使用 **SiliconFlow** 平台的 **Kimi-K2.7-Code** 模型
- 启用了分段回复功能（按句号分割）
- WebUI 监听端口 **6185**
- 支持多语言：中文、英文、日文、韩文、粤语

### 4.2 插件系统

AstrBot 支持丰富的插件生态，插件注册表位于 [plugins.json](file:///d:/ai/Documents/qq-web/Astrbot/data/plugins.json)。

#### 已注册插件分类

| 类别 | 插件名称 | 功能描述 |
|------|----------|----------|
| **记忆增强** | Iris Chat Memory | 长期记忆、知识图谱、用户画像 |
| **记忆增强** | Hindsight Memory | 接入 Hindsight Cloud 长期记忆 |
| **成本控制** | Token成本控制 | Token预算监控、缓存诊断、提示词优化 |
| **成本控制** | 配额中枢 | 按用户/群组限制调用次数和Token用量 |
| **媒体处理** | Koharu 漫画翻译 | 漫画图片翻译 |
| **媒体处理** | SerpApi 搜图 | 搜索引擎图片搜索 |
| **媒体处理** | Image Caption Cache | 图片转述结果缓存 |
| **游戏工具** | Minecraft 服务器监控 | MC服务器状态查询 |
| **游戏工具** | SIGNALIS 存档解密 | 游戏存档分析 |
| **实用工具** | Steam 价格查询 | 小黑盒价格查询 |
| **实用工具** | 易校园电费监控 | 电费余额监控和提醒 |
| **实用工具** | Firefly 博客管理 | 博客部署管理 |
| **安全工具** | LLM 告状机 | 安全告警消息推送 |
| **音乐工具** | Songloft 音乐控制 | 音乐服务器控制 |
| **优化工具** | AstrNa | AstrBot 框架优化 |

### 4.3 知识库模块

知识库数据存储在 `data/knowledge_base/` 目录，采用 **FAISS** 向量数据库：

```
knowledge_base/
├── <uuid>/                    # 知识库集合
│   ├── doc.db                 # 文档元数据
│   └── index.faiss            # FAISS 向量索引
├── kb.db                      # 知识库主数据库
├── kb.db-shm                  # SQLite 共享内存
└── kb.db-wal                  # SQLite 预写日志
```

**配置参数**（来自 cmd_config.json）：
- `kb_fusion_top_k`: 20 - 融合阶段取 top-k
- `kb_final_top_k`: 5 - 最终返回 top-k
- `kb_agentic_mode`: false - 是否启用智能体模式

### 4.4 WebUI 界面

WebUI 构建产物位于 `data/dist/`，包含以下主要页面组件：

| 组件 | 文件 | 功能 |
|------|------|------|
| Chat | ChatBoxPage, ChatPage | 聊天界面 |
| Config | ConfigPage, AstrBotConfig | 配置管理 |
| Console | ConsolePage, ConsoleDisplayer | 控制台日志 |
| KnowledgeBase | KBList, KBDetail | 知识库管理 |
| Platform | PlatformPage, AddNewPlatform | 平台管理 |
| Persona | PersonaPage, PersonaForm | 人设管理 |
| Settings | Settings | 系统设置 |
| CronJob | CronJobPage | 定时任务 |

---

## 5. GPT-SoVITS 语音合成引擎

### 5.1 技术架构

GPT-SoVITS 是一个**两阶段语音合成系统**：

```
┌─────────────────────────────────────────────────────────────────┐
│                    GPT-SoVITS 推理流程                        │
├─────────────────────────────────────────────────────────────────┤
│                                                               │
│  参考音频 (WAV)                    输入文本                    │
│       │                               │                        │
│       ▼                               ▼                        │
│  ┌───────────┐                  ┌─────────────┐               │
│  │ CN-Hubert │                  │ 文本预处理   │               │
│  │ 特征提取  │                  │ (Cleaner)   │               │
│  └────┬──────┘                  └──────┬──────┘               │
│       │                               │                        │
│       ▼                               ▼                        │
│  ┌───────────┐                  ┌─────────────┐               │
│  │ SoVITS    │                  │   BERT      │               │
│  │ 语义编码  │                  │ 语义特征    │               │
│  └────┬──────┘                  └──────┬──────┘               │
│       │                               │                        │
│       └──────────────┬────────────────┘                        │
│                      ▼                                        │
│            ┌─────────────────┐                                │
│            │     GPT 模型     │                                │
│            │  (S1: Text2Semantic)                            │
│            │  语义序列生成    │                                │
│            └────────┬────────┘                                │
│                     ▼                                         │
│            ┌─────────────────┐                                │
│            │   SoVITS 模型    │                                │
│            │  (S2: Synthesizer)                              │
│            │  声码器解码      │                                │
│            └────────┬────────┘                                │
│                     ▼                                         │
│            ┌─────────────────┐                                │
│            │   Vocoder        │                                │
│            │  (BigVGAN/HifiGAN)                              │
│            └────────┬────────┘                                │
│                     ▼                                         │
│               输出音频 (WAV)                                   │
│                                                               │
└───────────────────────────────────────────────────────────────┘
```

### 5.2 核心模块说明

#### 5.2.1 API 服务

**入口文件**: [api.py](file:///d:/ai/Documents/qq-web/GPT-SoVITS-v2pro-20250604-nvidia50/api.py)

**关键类**:

| 类名 | 职责 | 核心方法 |
|------|------|----------|
| `DefaultRefer` | 默认参考音频管理 | `is_ready()` |
| `Speaker` | 说话人模型封装 | 存储 GPT + SoVITS 模型 |
| `Sovits` | SoVITS 模型封装 | 存储 VQ 模型 + 配置 |
| `Gpt` | GPT 模型封装 | 存储 T2S 模型 + max_sec |
| `DictToAttrRecursive` | 字典转属性递归类 | 配置访问辅助 |

**API 端点**:

| 端点 | 方法 | 功能 |
|------|------|------|
| `/` | GET/POST | 语音合成推理 |
| `/set_model` | GET/POST | 切换模型权重 |
| `/change_refer` | GET/POST | 修改默认参考音频 |
| `/control` | GET/POST | 命令控制（restart/exit） |

**推理参数**:

| 参数 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `text` | string | - | 待合成文本 |
| `text_language` | string | - | 文本语言 |
| `refer_wav_path` | string | - | 参考音频路径 |
| `prompt_text` | string | - | 参考音频文本 |
| `prompt_language` | string | - | 参考音频语言 |
| `top_k` | int | 15 | 采样 top-k |
| `top_p` | float | 0.6 | 采样 top-p |
| `temperature` | float | 0.6 | 温度系数 |
| `speed` | float | 1 | 语速 |
| `cut_punc` | string | - | 分句符号 |

#### 5.2.2 配置管理

**入口文件**: [config.py](file:///d:/ai/Documents/qq-web/GPT-SoVITS-v2pro-20250604-nvidia50/config.py)

**关键配置项**:

```python
# 预训练模型路径映射
pretrained_sovits_name = {
    "v1": "GPT_SoVITS/pretrained_models/s2G488k.pth",
    "v2": "GPT_SoVITS/pretrained_models/gsv-v2final-pretrained/s2G2333k.pth",
    "v3": "GPT_SoVITS/pretrained_models/s2Gv3.pth",
    "v4": "GPT_SoVITS/pretrained_models/gsv-v4-pretrained/s2Gv4.pth",
    "v2Pro": "GPT_SoVITS/pretrained_models/v2Pro/s2Gv2Pro.pth",
    "v2ProPlus": "GPT_SoVITS/pretrained_models/v2Pro/s2Gv2ProPlus.pth",
}

# 全局配置类
class Config:
    sovits_path      # SoVITS 模型路径
    gpt_path         # GPT 模型路径
    is_half          # 是否半精度推理
    cnhubert_path    # CN-Hubert 路径
    bert_path        # BERT 路径
    infer_device     # 推理设备 (cuda/cpu)
    api_port         # API 端口 (9880)
```

**设备自动检测**（`get_device_dtype_sm()` 函数）：
- 根据 GPU 显存和算力自动选择设备
- 显存 < 4GB 或算力 < 5.3 自动降级为 CPU
- 自动决定是否使用半精度（fp16）

#### 5.2.3 模型模块

**核心文件**: [models.py](file:///d:/ai/Documents/qq-web/GPT-SoVITS-v2pro-20250604-nvidia50/GPT_SoVITS/module/models.py)

**关键类**:

| 类名 | 说明 | 主要功能 |
|------|------|----------|
| `StochasticDurationPredictor` | 随机时长预测器 | 预测音素时长 |
| `SynthesizerTrn` | SoVITS v1/v2 合成器 | 向量量化 + 解码器 |
| `SynthesizerTrnV3` | SoVITS v3/v4 合成器 | CFM 流匹配解码器 |
| `Generator` | HiFi-GAN 声码器 | 梅尔频谱转波形 |

**模型版本特性**:

| 版本 | 采样率 | 声码器 | 特性 |
|------|--------|--------|------|
| v1 | 32kHz | HiFi-GAN | 基础版本 |
| v2 | 32kHz | HiFi-GAN | 5k小时训练数据 |
| v2Pro | 32kHz | ERes2Net | 更高质量，低显存 |
| v3 | 24kHz | BigVGAN | 流式推理支持 |
| v4 | 48kHz | HiFi-GAN | 金属音修复，原生48k |

#### 5.2.4 文本处理

**目录**: `GPT_SoVITS/text/`

**模块职责**:

| 文件 | 功能 |
|------|------|
| `chinese.py` | 中文拼音转换、音素处理 |
| `japanese.py` | 日文音素处理（OpenJTalk） |
| `korean.py` | 韩文音素处理（g2pk2） |
| `cantonese.py` | 粤语音素处理（ToJyutping） |
| `cleaner.py` | 文本清洗和规范化 |
| `zh_normalization/` | 中文文本正则化（数字、时间等） |
| `LangSegmenter/` | 多语种自动检测和切分 |

**文本处理流程**:
```
输入文本 → LangSegmenter 语种检测 → 按语种切分 → 各语种 Cleaner → 音素序列 + BERT特征
```

#### 5.2.5 特征提取器

**目录**: `GPT_SoVITS/feature_extractor/`

| 文件 | 功能 |
|------|------|
| `cnhubert.py` | CN-Hubert 语音编码器（提取语义特征） |
| `whisper_enc.py` | Whisper 编码器（备选方案） |

**CN-Hubert**: 用于从参考音频中提取语义特征，作为 GPT 模型的条件输入。

#### 5.2.6 说话人验证

**文件**: [sv.py](file:///d:/ai/Documents/qq-web/GPT-SoVITS-v2pro-20250604-nvidia50/GPT_SoVITS/sv.py)

**SV 类**:
```python
class SV:
    def __init__(self, device, is_half):
        # 加载 ERes2NetV2 预训练模型
    
    def compute_embedding3(self, wav):
        # 计算说话人嵌入特征
```

用于 v2Pro 版本，提取说话人特征以增强音色相似度。

### 5.3 工具模块

#### 5.3.1 UVR5 音频分离

**目录**: `tools/uvr5/`

**功能**: 将音频中的人声与伴奏分离，支持多种模型：
- MDX-Net
- BS-Roformer
- Mel-Band Roformer

**使用方式**:
```bash
python tools/uvr5/webui.py <device> <is_half> <port>
```

#### 5.3.2 ASR 语音识别

**目录**: `tools/asr/`

**支持引擎**:
- **FunASR** (达摩院): 中文语音识别
- **Faster Whisper**: 多语种语音识别

**使用方式**:
```bash
# 中文 ASR
python tools/asr/funasr_asr.py -i <input> -o <output>

# 多语种 ASR
python tools/asr/fasterwhisper_asr.py -i <input> -o <output> -l <language>
```

#### 5.3.3 音频处理工具

| 文件 | 功能 |
|------|------|
| `slice_audio.py` | 音频自动切片（数据集准备） |
| `audio_sr.py` | 音频超分辨率（24k → 48k） |
| `subfix_webui.py` | 字幕修复工具 |

---

## 6. 依赖关系

### 6.1 qq-ai-assistant 依赖

#### 后端依赖（Maven）

**核心依赖**（参考 [pom.xml](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/pom.xml)）：

| 依赖 | 版本 | 用途 |
|------|------|------|
| Spring Boot | 3.2.0 | 应用框架 |
| Spring Security | - | 安全认证 |
| Spring Data JPA | - | 数据访问 |
| Spring WebSocket | - | WebSocket 通信 |
| MySQL Connector | - | MySQL 驱动 |
| H2 Database | - | 嵌入式数据库（开发/测试） |
| SQLite JDBC | 3.45.2.0 | SQLite 驱动 |
| MinIO | 8.5.7 | 对象存储 |
| JJWT | 0.12.3 | JWT 令牌 |
| FastJSON | 2.0.32 | JSON 处理 |
| Caffeine | - | 本地缓存 |
| Groovy | 3.0.22 | 脚本插件引擎 |
| Thumbnailator | 0.4.20 | 图片处理 |

#### 前端依赖（npm）

**核心依赖**（参考 [package.json](file:///d:/ai/Documents/qq-web/qq-ai-assistant/frontend/package.json)）：

| 依赖 | 版本 | 用途 |
|------|------|------|
| Vue | 3.5.30 | 前端框架 |
| Vue Router | 4.6.4 | 路由管理 |
| Markdown-It | 14.1.0 | Markdown 渲染 |
| DOMPurify | 3.1.6 | HTML 净化 |
| Vite | 8.0.1 | 构建工具 |

### 6.2 AstrBot 依赖

AstrBot 作为二进制分发，依赖项已内置。主要运行时组件：

| 组件 | 版本 | 用途 |
|------|------|------|
| Python | 3.x | 运行时 |
| SQLite | - | 数据库存储 |
| FAISS | - | 向量检索 |
| Vue.js | 3.x | WebUI 前端 |

### 6.3 GPT-SoVITS 依赖

**主要 Python 包**（参考 [requirements.txt](file:///d:/ai/Documents/qq-web/GPT-SoVITS-v2pro-20250604-nvidia50/requirements.txt)）：

| 包名 | 版本 | 用途 |
|------|------|------|
| PyTorch | - | 深度学习框架 |
| PyTorch-Lightning | >=2.4 | 训练框架 |
| Transformers | 4.43-4.50 | 预训练模型 |
| Gradio | <5 | WebUI 框架 |
| FastAPI | >=0.115.2 | API 服务 |
| Librosa | 0.10.2 | 音频处理 |
| FunASR | 1.0.27 | 语音识别 |
| PEFT | - | 参数高效微调 |
| ONNXRuntime | - | ONNX 推理 |
| CTranslate2 | 4.x | 翻译加速 |

---

## 7. 项目运行方式

### 7.1 qq-ai-assistant 运行

#### 后端运行

```bash
cd qq-ai-assistant/backend

# 使用 Maven 启动（开发模式）
mvn spring-boot:run

# 或打包后运行
mvn clean package
java -jar target/qq-ai-assistant-1.0-SNAPSHOT.jar

# 服务访问地址: http://localhost:8081
```

**配置修改**:
- 编辑 `src/main/resources/application.yml` 修改数据库连接等配置
- 环境变量覆盖：通过 `.env` 文件或系统环境变量覆盖配置

#### 前端运行

```bash
cd qq-ai-assistant/frontend

# 安装依赖（首次运行）
npm install

# 启动开发服务器
npm run dev

# 构建生产版本
npm run build

# 开发服务器访问地址: http://localhost:5173
```

**代理配置**:
- Vite 已配置代理，`/api`、`/images`、`/uploads` 转发到后端 `http://localhost:8081`
- WebSocket `/ws` 转发到后端 WebSocket

### 7.2 AstrBot 运行

**启动方式**（Windows）：
```bash
# 直接运行（二进制版本）
.\Astrbot\AstrBot.exe

# 或通过启动脚本
# WebUI 访问地址: http://localhost:6185
```

**配置修改**:
- 编辑 `data/cmd_config.json` 修改核心配置
- 通过 WebUI 管理插件和知识库

### 7.3 GPT-SoVITS 运行

#### API 模式
```bash
cd GPT-SoVITS-v2pro-20250604-nvidia50

# 启动 API 服务
python api.py -s <sovits模型路径> -g <gpt模型路径> -dr <参考音频> -dt <参考文本> -dl zh

# 使用默认配置启动（需提前配置 config.py）
python api.py

# 指定端口和设备
python api.py -p 9880 -d cuda -a 0.0.0.0

# 启用流式返回
python api.py -sm normal -mt ogg
```

#### WebUI 模式
```bash
# 启动主 WebUI
python webui.py

# 指定语言
python webui.py zh

# 启动推理专用 WebUI
python GPT_SoVITS/inference_webui.py
```

#### CLI 模式
```bash
python GPT_SoVITS/inference_cli.py \
    --gpt_model <模型路径> \
    --sovits_model <模型路径> \
    --ref_audio <参考音频> \
    --ref_text <参考文本> \
    --ref_language 中文 \
    --target_text <目标文本> \
    --target_language 中文 \
    --output_path <输出目录>
```

### 7.4 API 调用示例

#### 基本推理
```bash
# GET 请求
curl "http://localhost:9880?text=你好世界&text_language=zh"

# POST 请求
curl -X POST http://localhost:9880 \
    -H "Content-Type: application/json" \
    -d '{"text": "你好世界", "text_language": "zh"}'
```

#### 指定参考音频
```bash
curl -X POST http://localhost:9880 \
    -H "Content-Type: application/json" \
    -d '{
        "refer_wav_path": "reference.wav",
        "prompt_text": "参考文本内容",
        "prompt_language": "zh",
        "text": "待合成文本",
        "text_language": "zh",
        "top_k": 20,
        "top_p": 0.6,
        "temperature": 0.6
    }'
```

---

## 8. 配置管理

### 8.1 qq-ai-assistant 配置文件

| 文件 | 用途 | 格式 |
|------|------|------|
| `application.yml` | 后端核心配置（数据库、服务地址等） | YAML |
| `.env` | 环境变量覆盖（生产环境） | 键值对 |

**关键配置项**（参考 [application.yml](file:///d:/ai/Documents/qq-web/qq-ai-assistant/backend/src/main/resources/application.yml)）：

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `server.port` | 8081 | 后端服务端口 |
| `spring.datasource.url` | SQLite 内存库 | 数据库连接 |
| `astrbot.api-url` | http://localhost:6185 | AstrBot API 地址 |
| `napcat.api-url` | http://localhost:6100 | NapCat API 地址 |
| `gpt-sovits.api-url` | http://localhost:8000 | GPT-SoVITS API 地址 |
| `jwt.secret` | (随机生成) | JWT 密钥 |
| `jwt.expire` | 86400000 | Token 过期时间（毫秒） |

### 8.2 AstrBot 配置文件

| 文件 | 用途 | 格式 |
|------|------|------|
| `cmd_config.json` | 核心配置 | JSON |
| `plugins.json` | 插件注册表 | JSON |
| `skills.json` | 技能配置 | JSON |
| `mcp_server.json` | MCP 服务器 | JSON |
| `data/config/astrbot_plugin_*.json` | 各插件配置 | JSON |

### 8.3 GPT-SoVITS 配置文件

| 文件 | 用途 |
|------|------|
| `config.py` | 全局配置（模型路径、设备、端口等） |
| `GPT_SoVITS/pretrained_models/` | 预训练模型文件 |
| `tools/uvr5/uvr5_weights/` | UVR5 模型权重 |
| `tools/asr/models/` | ASR 模型文件 |

---

## 9. 数据存储

### 9.1 qq-ai-assistant 数据

| 类型 | 存储方式 | 说明 |
|------|----------|------|
| 消息数据 | SQLite/MySQL/H2 | 通过 JPA 访问 |
| 文件上传 | MinIO/本地文件系统 | 图片、附件存储 |
| 用户会话 | Redis（可选） | 用户登录状态 |
| 缓存 | Caffeine | 本地缓存 |

### 9.2 AstrBot 数据

| 目录 | 存储内容 |
|------|----------|
| `data/knowledge_base/` | 知识库向量数据（FAISS + SQLite） |
| `data/config/` | 配置文件 |
| `data/t2i_templates/` | 图生图模板 |
| `data/data_v4.db` | 主数据库 |

### 9.3 GPT-SoVITS 数据

| 目录 | 存储内容 |
|------|----------|
| `GPT_SoVITS/pretrained_models/` | 预训练模型 |
| `logs/` | 训练日志 |
| `SoVITS_weights_*/` | SoVITS 微调权重 |
| `GPT_weights_*/` | GPT 微调权重 |

---

## 10. 开发与调试

### 10.1 调试记录

项目包含一个调试文档 [debug-api-json-error.md](file:///d:/ai/Documents/qq-web/debug-api-json-error.md)，记录了以下问题：
- API JSON 解析错误处理
- 音频加载错误处理
- 头像上传连接重置问题

### 10.2 TRAE 开发环境

项目包含 `.trae/` 目录，用于 TRAE IDE 开发环境配置：
- `documents/`: 设计文档
- `specs/`: 需求规格说明

---

## 11. 版本与更新

### 11.1 qq-ai-assistant

- **后端版本**: 1.0-SNAPSHOT（Maven 项目）
- **前端版本**: 1.0.0（Vue 3 + Vite）

### 11.2 AstrBot

- **配置版本**: `config_version: 2`（来自 cmd_config.json）
- **WebUI**: 构建版本已打包在 `data/dist/`

### 11.3 GPT-SoVITS

- **当前版本**: v5turbo（运行时已从 v2Pro 迁移；安装目录、推理配置由 gpt-sovits.install-dir / infer-config 配置）
- **支持版本**: v1, v2, v2Pro, v2ProPlus, v3, v4, v5dev, v5turbo
- **权重兼容性**: v5 的 init_vits_weights 会按 checkpoint（hash / 文件头 / 体积）自动识别架构，
  v2Pro 架构的 SoVITS 权重可直接加载（实测输出 32kHz）；v5turbo 架构输出 48kHz
- **关键参数**: parallel-infer 必须开启（关闭会提前截断合成）；长文本按 120 字分片；split-bucket 默认关闭
- **模型文件**: 需单独下载预训练权重

---

## 附录：常见问题

### Q: qq-ai-assistant 如何集成 AstrBot 和 GPT-SoVITS？
A: 在 `application.yml` 中配置各服务的 API 地址和 Token：
- `astrbot.api-url`: AstrBot API 地址（默认 http://localhost:6185）
- `napcat.api-url`: NapCat 平台适配器地址（默认 http://localhost:6100）
- `gpt-sovits.api-url`: GPT-SoVITS API 地址（默认 http://localhost:8000）

### Q: qq-ai-assistant 支持哪些数据库？
A: 支持三种数据库：
- **SQLite**（默认，内存模式）：开发测试使用
- **MySQL**：生产环境推荐
- **H2**：嵌入式数据库，用于快速原型

### Q: AstrBot 如何连接 QQ 平台？
A: 需要通过平台适配器（如 NapCat）连接，配置在 `platform` 字段中。

### Q: GPT-SoVITS 如何训练自定义语音？
A: 
1. 准备音频数据（至少1分钟）
2. 使用工具进行音频切片和 ASR 标注
3. 在 WebUI 中配置训练参数
4. 依次训练 S1（GPT）和 S2（SoVITS）模型

### Q: 如何添加新插件到 AstrBot？
A: 
1. 在插件市场找到插件
2. 通过 WebUI 安装或手动下载
3. 配置插件参数（生成对应的 config.json）

### Q: 知识库如何使用？
A: 
1. 在 WebUI 创建知识库集合
2. 上传文档或文本
3. 在 `cmd_config.json` 中启用知识库
4. 配置 `kb_final_top_k` 控制返回数量

---

## 12. QQ 官方机器人通道（2026-11 新增）

> 与 NapCat/SnowLuma 并列的第三种 IM 渠道。代码集中在 `backend/src/main/java/com/qqai/im/official/` 与 `adapter/im/OfficialImAdapter.java`。

### 12.1 类职责

| 类 | 职责 |
|---|---|
| `OfficialBotGateway` | access_token（2h 缓存）、`/gateway` 地址（10min 缓存 + 频控冷却）、WebSocket 连接/心跳/Identify/READY、群文本与富媒体发送/自带准入、群信息与成员列表 |
| `OfficialMessagingPolicy` | 被动回复 60 分钟窗口（首次接收时间、重启回查入库时间）、主动消息本地滑窗频控（Bot 30/分、单群 20/分、单群 1000/上海自然日，可配置），超限在发 HTTP 前拒绝 |
| `OfficialMessageIngestService` | 官方事件 → `messages/chat_groups`；附件下载、引用/转发落库、绑定码处理、owner 自动绑定 |
| `OfficialMessageNormalizer` | 纯函数归一化：`content/msg_elements/mentions/attachments` → 文本、@、引用、转发；`faceType` → CQ 表情 |
| `OfficialReplyService` | @ 消息 → `ChatProvider` → 被动回复（`msg_id` + `msg_seq`）→ 回复落库 |
| `OfficialReplySequencer` | 同一 source message 的 `msg_seq` 递增（1..5），文本与语音共用，超限 429 |
| `OfficialTtsService` | 合成前校验源消息归属/被动窗口/主动配额 → GPT-SoVITS 生成 → 群媒体副本 → `/v2/groups/{openid}/files` 上传 → `msg_type=7` 发送 → 落库 VOICE |
| `OfficialBotIdentity` | READY 下发的真实昵称，供 @ 显示、回复昵称、群名旧名替换使用 |
| `OfficialImAdapter` | `ImGateway` 实现：网页文本/@/回复段 → 官方被动消息；图片段（base64/本地路径）与群文件上传/发送（`files` + `msg_type=7`，≤5MB，文本与媒体分条）；渠道上限随能力位 `maxUploadMb` 下发 |
| `OfficialBindingService` | openid 绑定（6 位绑定码）、`hasAccess`、owner 自动可见 |

### 12.2 关键流程

**入站**
```text
WS 事件（GROUP_AT_MESSAGE_CREATE / GROUP_MESSAGE_CREATE）
→ Gateway.handlePayload（mentions.is_you 判断是否 @）
→ IngestService.ingest
   → Normalizer（文本/@/引用/转发）
   → MessageService.saveMessage（按 (groupId,messageId) 幂等）
   → 附件逐个下载（失败保留远端 URL）
   → GroupService.saveOfficialGroupInfo + ensureActiveOwnerBinding
   → 广播 new_message
→ 若 @：ReplyService.replyAsync
```

**出站（被动回复）**
```text
ChatProvider.chat → 文本
→ Gateway.admitMessage：带 msg_id 校验被动窗口（60 分钟；源消息接收时间优先使用事件首次观察，重启后回查入库时间）
→ Sequencer.next(group, sourceMsgId)
→ POST /v2/groups/{openid}/messages  {msg_type:0, content, msg_id, msg_seq}
→ 成功后写 messages(self_qq=official, self_message=true) + 广播
```

**出站（网页群图片/文件）**
```text
OutboundMediaService.sendMedia → ImGateway（按渠道 Routing）
→ OfficialImAdapter：图片段读 base64/本地文件（≤5MB）→ Gateway.uploadGroupMedia(file_type=1) → Gateway.sendGroupMedia(msg_type=7, media.file_info)
→ 可选附加文本另发 Gateway.sendGroupMessage(msg_type=0)；带 reply 时每次消息共用 msg_id 且通过 Sequencer 取不同 msg_seq
→ uploadGroupFile：读取普通文件（≤5MB）→ uploadGroupMedia(file_type=4) → sendGroupMedia(..., 无 msg_id，消耗主动配额)
→ 官方失败/窗口过期/主动超限：适配器/服务透出可读原因，网页接口 503 返回该原因
```

**TTS（两步）**
```text
GptSovitsService.generateVoice → /uploads/tts/<owner>/...
→ 复制到 /images/voice/<openid>/<date>/（走群 ACL）
→ POST /v2/groups/{openid}/files（file_type=3, file_data=Base64, srv_send_msg=false）→ file_info
→ POST /v2/groups/{openid}/messages  {msg_type:7, media:{file_info}, msg_id, msg_seq}
→ 写 messages(VOICE) + 广播
```

### 12.3 协议字段速查

| 场景 | 官方字段 | 项目映射 |
|---|---|---|
| 消息类型 | `message_type` 0/3/101/102/103 | TEXT / APP / — / FORWARD / REPLY |
| @ | `mentions[].member_openid` + `is_you` | 文本里的 `<@openid>` → `@昵称` |
| 表情 | `<faceType=N,...>` | `[CQ:face,id=N]` |
| 引用 | `message_type=103` + `msg_elements` | `replyToNickname/replyToContent` + `messageType=REPLY` |
| 合并转发 | `message_type=102` + 递归 `msg_elements`，或 `[群聊的聊天记录] === 消息 N ===` 扁平摘要 | `forwardContent` JSON（userNickname/content/messageType） |
| 附件 | `attachments[].content_type/url/voice_wav_url` | 本地 `/images/<type>/<openid>/`；失败保留远端 URL |
| 被动回复 | `msg_id` + `msg_seq` | Sequencer 分配，文本/语音共用 |

### 12.4 已知限制

- 单 active 机器人、单 WebSocket；`msg_seq` 计数默认 Redis 共享（`qqai:official:seq:*`，故障回退进程内，单实例语义）。
- session resume 已实现（op=6 + 6 秒回退 Identify，op=9 清 session）；断线期间事件仍可能丢失。
- 网页向官方群发图片/文件已接线（单文件 ≤5MB；图片可被动回复，文件为主动上传）；本机仅通过单测/mock HTTP/只读前端夹具验证，真实官方群发送待线上凭据与 IP 白名单。
- 群名不会随机器人改名自动更新，使用 `previous_bot_name` 做旧名替换（启发式）。
- 主动消息默认 Bot 30/分、单群 20/分、单群 1000/日（上海自然日）；被动默认 60 分钟；均可用 `official.messaging.*` 覆盖。主动配额多实例不共享、最终以官方错误码为准；窗口过期或未知接收时间会拒绝并提示，不自动改发主动。

详见 `doc/LIMITATIONS.md` 与 `doc/OFFICIAL-ADAPTER-PLAN.md`。

## 13. 多渠道能力对齐（2026-11-25）

### 13.1 能力位（`ImChannelService.Capabilities`，15 位）

语义：`true` = 代码已接线且该渠道支持；协议支持但未实现的保持 `false`，避免前端假支持。

| 位 | NapCat | SnowLuma | 官方 | 说明 |
|---|---|---|---|---|
| loginQr / vncLogin / addBotQr | ✅ / ❌ / ❌ | ❌ / ✅ / ❌ | ❌ / ❌ / ✅ | 登录形态 |
| qqNumberIdentity | ✅ | ✅ | ❌ | 官方用 openid |
| historyBackfill | ❌ | ❌ | ❌ | 均未实现 |
| activePush / groupInfo / groupMemberList | ✅ | ✅ | ✅ | |
| recall | ✅ | ✅ | ❌ | 撤回同步 |
| privateMessage | ✅ | ✅ | ❌ | 私聊（含媒体/文件） |
| fileSend | ✅ 20MB | ✅ 20MB | ✅ 群聊 5MB | 群文件 + 私聊文件；官方 `files` + `msg_type=7`，上限由 `capabilities.maxUploadMb` 下发 |
| forwardSend | ✅ | ✅ | ❌ | 合并转发发送 |
| reaction | ✅ | ✅ | ❌ | 表情回应 |
| poke | ✅ | ✅ | ❌ | 戳一戳 |

### 13.2 事件与出站映射

| 功能 | 入站 | 出站 | 落库/推送 |
|---|---|---|---|
| 撤回 | `notice.group_recall` | — | `messages.recalled/recalled_at` → WS `message_recalled` |
| 表情回应 | `notice.group_msg_emoji_like` | `set_msg_emoji_like` | `message_reactions`（按 emoji 聚合）→ WS `message_reaction` |
| 戳一戳 | `notice.notify[poke]` | `send_group_poke`（SnowLuma 回退 `group_poke`） | 不落库 → WS `message_poke` |
| 私聊 | `message_type=private` | `send_private_msg` / `upload_private_file` | 会话 id `private_<QQ>`，复用 messages/chat_groups |
| 合并转发 | `get_forward_msg` | `send_group_forward_msg` | `forward_content` JSON |

### 13.3 关键类

- 契约：`capability/im/ImGateway`、`ImChannelService`
- 适配：`adapter/im/NapCatImAdapter`、`OfficialImAdapter`、`RoutingImGateway`
- 业务：`RootWebhookController`（入站分派）、`GroupController`（发送/转发/表情/戳）、`OutboundMediaService`（群/私聊媒体与文件）
- 数据：`MessageService.markRecalled`、`MessageReactionService`

### 13.4 已知限制

- 表情只存聚合计数，不记录「谁贴的」（通知不带用户身份）。
- 私聊会话需先收到对方消息才会出现在侧边栏，没有「新建私聊」入口。
- 私聊媒体同步下载（群聊走 RabbitMQ 异步）。
- 官方渠道支持群文本/@/图片/语音/群文件发送（≤5MB）；仍不支持撤回/私聊/合并转发/表情/戳一戳，前端按能力位隐藏。
- 前端 `ChatInterface.vue` 已拆为 `useChatMessages`、`useChatDigest`、`useChatSearch`、`useChatComposer`、`useChatSelection` 五个 composable，并由 `frontend/scripts/check-chat-composables.mjs` 纳入 guard（禁止主组件 script 直接调用 `messageApi` / 超 130 行）。

详见 `doc/CHANNEL-PARITY.md` 与 `doc/IM-CHANNEL.md`。

## 14. 性能优化（2026-12-05 初步）

- **keyset 分页**：`MessageRepository.findBeforeCursor` + `MessageService.getMessagesBefore` + `GET /api/messages/group/{id}/before`；前端 `loadMoreMessages` 用 `(serverRecvMs,id)` 游标。深翻页 O(offset)→O(log N+k)。
- **WS 广播倒排**：`FrontendMessageWebSocketHandler.groupSessions`（groupId→sessionIds），广播只遍历订阅者。
- **搜索 FULLTEXT**：`FullTextSearchSupport` 启动建 ngram 索引，关键词走 `MATCH...AGAINST`；不可用/单字回退 30 天时间窗 LIKE。
- **列表不 COUNT**：`/paged` 默认 `withTotal=false`，多取 1 条判 `hasMore`。
- **媒体去重**：`media_objects` 按 (群, 类型, SHA-256) 复用文件；`MediaDownloadService.sha256Hex`。
- **冷热分离**：`MessageColdArchiveService` 用 `CREATE TABLE ... LIKE messages` 建 `messages_archive`，按 `send_time` 分批整行搬迁（INSERT SELECT + DELETE 同事务）；`getMessagesBefore` 热表不足时用 `findBeforeCursorArchive` 补位再统一排序。开关 `archive.cold.enabled`（默认 false，180 天/1000 条/200 批），接口 `/api/messages/archive/cold`。与 `MessageArchiveService` 的逻辑归档（archived 标记 + JSON 导出）是两套语义。
- 索引结论：`(group_id, server_recv_ms)` 反向扫描已含主键 id 的倒序，无需额外复合索引（EXPLAIN 无 Sort）。
- 实测与复现：`doc/PERFORMANCE.md`。

---

**文档生成时间**: 2026-08-21（2026-12-16 增补官方出站媒体/频控与前端 composables）
**更新内容**: 积分系统 + 月卡订阅体系、清理无用文件、统一异常处理；2026-11-24 增补官方机器人通道与限制；2026-11-25 增补多渠道能力位与撤回/私聊/文件/转发/表情/戳一戳；2026-12-05 增补性能优化与冷热分离；2026-12-16 增补官方群图片/文件出站（5MB）、被动窗口/主动频控本地策略与 ChatInterface composable 拆分
**项目路径**: `d:\ai\Documents\qq-web`
