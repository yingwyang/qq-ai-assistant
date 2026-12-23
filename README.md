# QQ AI Assistant

**1.0 终版目标**　群成员可以在授权的 QQ 群里提问，点击引用核对原文。没有检索结果时明确提示，模型失败时可核对积分和请求记录。以 Web 版交付。

[终版范围与发布条件](doc/FINAL-SCOPE.md) · [2026-12-23 验收记录](doc/ACCEPTANCE-2026-12-23.md) · [独立评测基线](doc/RAG-独立评测报告.md)

QQ AI Assistant 是一款基于 NapCat / SnowLuma / QQ 官方机器人 + AstrBot 的 QQ 群智能管理平台，集成了消息实时收发、AI 对话、智能摘要、TTS 语音合成、积分订阅体系和管理后台等功能。

## 历史进度

> **2026-12-16 状态快照**：后端全量测试 **695 项**（694 通过 + 1 项可选真实 Redis 集成测试默认跳过，0 失败/错误）；外观设置支持浅色 / 深色 / 跟随系统，以及 **暖砂（Claude 风，默认）/ 经典蓝** 两套界面风格（默认跟随设备、跨标签页同步；暖砂覆盖登录、主工作台、AstrBot、用户中心、积分订阅、管理后台与使用文档，令牌守卫校验 AA 对比度）；Redis 共享状态已覆盖限流计数、JWT 登出黑名单、官方 `msg_seq` 与 WebSocket 广播 Pub/Sub（故障自动回退内存/RabbitMQ）；新增邀请码后台管理与 `/login` 注册门禁端到端验证；新增邮箱验证码找回密码（`/reset-password` + SMTP，Flyway V4）；计划任务统一无窗口启动（修复每 10 分钟闪 cmd 窗口）；媒体下载修复测试监听器抢占共享 RabbitMQ 导致永久“下载中”（测试隔离 + 4 并发×prefetch 2 + 超时补偿自愈，已清理 883 条遗留）；RAG 100 题答案复测 RAG 4.39 / 全量 3.13 / 无检索 1.49（良好率 85.0% / 51.0% / 6.0%，300 条结果 0 错误）；组件控制统一托管 5 个组件（NapCat、SnowLuma、AstrBot、GPT-SoVITS、RAG Embedding sidecar），支持独立启停/重启、自动启动开关与知识库卡片按 sidecar 实际运行态提示混合召回或关键词兜底；管理后台 17 页暗色主题体检通过。看门狗自愈、Prometheus 指标与 traceId 链路追踪保持。三渠道（NapCat / SnowLuma / 官方机器人）能力按渠道位降级——本轮补齐 **官方群出站图片/文件**（`files` 上传 + `msg_type=7`，单文件 ≤5MB，超限/频控/被动窗口可读提示；NapCat/SnowLuma 仍为 20MB）和 **官方被动回复 60 分钟窗口、主动消息本地频控（Bot 30/分、单群 20/分、单群 1000/日，配置可调；失败不会盲发）**；官方 TTS 在合成/上传前预检窗口与主动配额，超大文件优先提示渠道 5MB 上限；`ChatInterface.vue` 已拆为 5 个职责 composables（消息/日报/搜索/输入附件/选择分析）并加拆分守卫。渠道差异与证据见 [doc/CHANNEL-PARITY.md](doc/CHANNEL-PARITY.md)；官方真实群联调仍需线上凭据与 IP 白名单，本轮以单测、HTTP mock 与只读浏览器夹具验收。
> **当前状态（2026-12-17）**：内容与文档批次 C0–C4 完成。26 篇站内文档逐篇复核并更新，覆盖 17 个管理页面、5 个组件、3 个渠道、邀请码注册门禁、邮箱找回密码、人工确认收款、失败计费口径、本地 RAG 与官方渠道边界；`doc/README.md` 归档为历史总览，`doc/user-manual.md` 对齐现行流程。`check-docs-drift.mjs` 纳入 `npm run guard` 并检查旧口径、frontmatter 与 85 个站内链接；`DocView` 修复长表格和长行内代码在窄屏的横向溢出。前端 `guard`、`build`、`budget` 通过（入口 56.54KB / 60KB）；Edge Playwright 实测 `/docs` 26 篇全部打开、85 个链接可解析、搜索与深色切换正常、390px 无页面横向溢出。同日完成 V5 计费预授权：后端全量 `mvn test` 实际运行 136 个测试类、707 项（706 通过 + 1 跳过，0 失败/错误），其中新增 11 项预授权并发/账本测试和 5 项三接口真实控制器顺序测试。
> **成本风控第二阶段（2026-12-17，V6）**：网页聊天、群聊分析、选中消息分析统一复用 BYOK 判定（仅明确匹配本人提供商与完整 Key 时 `cost=0,billing=byok`；`default`/空模型、掩码 Key 仍平台计费）。付费预授权实际费用高于实收时，差额记入 `/WAIVED` 与风险事件；管理员免费、配额、每日封顶保留计费口径影子成本但归计划内赠送。新增 `CreditRiskService` 日吸收额熔断（全站默认 1000 / 单用户默认 200，环境变量配置，仅拦新付费调用，次日重置）与 `qqai.credit.*` 指标；后台「用户积分」AI 成本风控卡展示吸收/限额、赠送成本、计费口径总成本、在途冻结和分页事件，并可跳该用户资金流水；管理员只读 API `/api/credits/admin/risk/summary` 与 `/incidents`。后端全量实跑 **137 个测试类、713 项（712 通过 + 1 可选真实 Redis 跳过，0 失败/错误）**，定向新增熔断/赠送影子成本/事故查询/指标、三接口 BYOK 零扣费和 ADMIN/匿名/普通用户 API 权限测试；前端 guard、构建、预算通过。
> **RAG 邻域证据与可信评测第三阶段（2026-12-17）**：落地开题承诺的消息前后邻域扩展——普通检索 Top-K 锚点/排名/评测口径不变，生成链路最多补同群前后各 2 条有效消息，按离锚点由近到远分配单条 ≤120 字、单锚点邻域合计 ≤240 字预算；删除/撤回/归档消息排除，查询失败仅降级无邻域。证据编号先保留全部锚点 `1..K`，再追加去重邻域并与 `/send` citations 一一对应；`/api/kb/search?neighbors=true` 只嵌套返回邻域，默认契约不变。新增可复现 `eval_stats.py`：对既有 100 题 × 3 组同源单次评分计算 20,000 次 bootstrap 95% CI 与配对随机化检验（RAG 4.39 [4.17,4.59]，相对全量拼接 +1.26 [0.87,1.65]、相对无检索 +2.90 [2.63,3.15]，p 均 0.00005；不宣称消除同源裁判偏差）；`eval_answer.py` 支持分离作答/裁判模型、重复采样和模型/run 元数据。最终部署 jar 在已增长的真实语料（目标群 46,710 条有效消息 / 38,835 行向量）上做 100 题只读邻域覆盖复测：锚点命中 93/100、加邻域后 gold 覆盖仍 93/100，无邻域救回；平均 24.83 条证据、新增邻域 19.83 条、正文均值 608.4 字、最大 1330 字——结论是补充语境，未观察到检索覆盖或答案质量增益。最终 `mvn test` **139 个测试类、720 项（719 通过 + 1 可选真实 Redis 跳过，0 失败/错误）**，新增邻域器 5 项与控制器参数/空数组/嵌套契约 2 项；12 项 Python 工具测试、前端 guard/build/budget 通过。
> 已知短板与演进建议见 [doc/LIMITATIONS.md](doc/LIMITATIONS.md)；答辩/技术细节阅读路径见 [doc/THESIS-GUIDE.md](doc/THESIS-GUIDE.md)。

## 技术栈

| 层级 | 技术 |
|------|------|
| 前端 | Vue 3.5 · Vue Router 4 · Vite 8 · ECharts 6 |
| 后端 | Spring Boot 3.2.0 · Java 21（编译目标 17） · Spring Data JPA |
| 数据库 | MySQL 8.0 · H2 (开发) |
| 消息队列 | RabbitMQ 3.12 |
| Redis | Redis 7+（默认启用：限流 / JWT 黑名单 / msg_seq / WebSocket 广播；故障回退内存或 RabbitMQ） |
| 对象存储 | MinIO |
| 安全 | JWT（HttpOnly Cookie 承载） + Spring Security 权限矩阵 |
| 可观测性 | Micrometer + Prometheus（`/actuator/prometheus`） · traceId 透传（`X-Trace-Id`） · 业务指标 `qqai.inbound` / `qqai.ai.chat` / `qqai.reply.send` / `qqai.tts.*` / `qqai.credit.*` |
| AI 引擎 | AstrBot（对话/摘要） · GPT-SoVITS（语音合成） |
| QQ 协议 | NapCat / SnowLuma（OneBot 11）· QQ 官方机器人（OpenAPI + WebSocket） |
| 插件 | Groovy 脚本引擎 |

> 上表里除了「自研的 Spring Boot 后端 + Vue 前端 + 4 个 Groovy 插件脚本」之外，全部是第三方：
> IM 接入支持 NapCat、SnowLuma（OneBot 11，外部容器）与 QQ 官方机器人；后台「IM 接入」切换，详见 [doc/IM-CHANNEL.md](doc/IM-CHANNEL.md)。
>
> AstrBot、NapCat、GPT-SoVITS、MySQL、RabbitMQ、MinIO 需要单独安装运行；前端还用到
> markdown-it（Markdown 渲染）、DOMPurify、ECharts 等。**版本、用途与许可证逐项列在
> [第三方组件与外部依赖](#第三方组件与外部依赖)**。

## 目录结构

```
qq-ai-assistant/
├── backend/                     # Spring Boot 后端
│   ├── src/main/java/com/qqai/
│   │   ├── controller/          # REST API 控制器 (30个)
│   │   ├── service/             # 业务逻辑层 (56个)
│   │   ├── im/official/         # 官方机器人通道（Gateway/Ingest/Normalizer/Reply/TTS）
│   │   ├── adapter/             # 能力适配器（IM / Chat / TTS）
│   │   ├── entity/              # JPA 实体 (28个)
│   │   ├── repository/          # 数据访问层 (24个)
│   │   ├── config/              # Spring 配置类（含 TraceIdFilter）
│   │   ├── security/            # JWT 认证模块
│   │   ├── consumer/            # MQ 消费者 (5个)
│   │   ├── websocket/           # WebSocket 处理
│   │   ├── metrics/             # 业务指标记录器（Micrometer）
│   │   ├── plugin/              # Groovy 插件引擎
│   │   ├── exception/          # 异常处理体系
│   │   ├── common/             # 通用工具
│   │   └── dto/                # 数据传输对象
│   ├── src/main/resources/
│   │   ├── application.yml.example   # 配置模板
│   │   ├── db/migration/            # Flyway 迁移脚本
│   │   ├── init-mysql*.sql          # 数据库初始化脚本
│   │   └── prompts.yml             # AI 提示词模板
│   ├── plugins/                 # Groovy AI 插件 (4个)
│   ├── scripts/                 # Python 辅助脚本
│   └── pom.xml
│
├── frontend/                    # Vue.js 前端
│   ├── src/
│   │   ├── views/               # 页面视图 (5个)
│   │   ├── views/admin/         # 管理后台子页 (17个)
│   │   ├── components/          # UI 组件 (23个)
│   │   ├── components/credits/ # 积分/订阅组件
│   │   ├── composables/        # 组合式函数 (22个)
│   │   ├── services/api.js     # API 请求封装
│   │   ├── router/index.js     # 路由配置
│   │   ├── docs/               # 内置 Markdown 文档 (26个)
│   │   └── utils/              # 工具函数
│   ├── public/                  # 静态资源
│   ├── index.html
│   ├── vite.config.js
│   └── package.json
│
├── doc/                         # 项目文档
│   ├── README.md                # 详细技术文档
│   ├── CODE_WIKI.md             # 代码百科
│   ├── DEFENSE_GUIDE.md         # 安全加固说明
│   ├── MEDIA_TROUBLESHOOTING.md # 媒体（图片/语音/视频）入库排查手册
│   ├── AI_SUMMARY_TROUBLESHOOTING.md # AI 摘要链路排查手册
│   └── user-manual.md           # 用户手册
│
├── .env.example                 # 环境变量模板
├── docker-compose.yml           # Docker 部署编排
├── .gitignore
└── README.md                    # 本文件
```

## 环境要求

| 组件 | 版本 | 说明 |
|------|------|------|
| JDK | 17+ | Java 开发环境 |
| Node.js | 18+ | Node 运行环境 |
| npm | 9+ | 包管理器 |
| MySQL | 8.0+ | 主数据库 |
| RabbitMQ | 3.12+ | 消息队列 |
| Redis | 7+ | 共享状态（默认启用；不可用时自动回退内存/RabbitMQ） |
| MinIO | 最新版 | 对象存储（可选） |
| Maven | 3.8+ | 后端构建工具 |
| Git | 2.x | 版本控制 |

## 快速开始

### 1. 克隆项目

```bash
git clone <repository-url>
cd qq-ai-assistant
```

### 2. 初始化数据库

```bash
# 登录 MySQL 并执行初始化脚本
mysql -u root -p
SOURCE backend/src/main/resources/init-mysql.sql
```

### 3. 配置后端（环境变量 / `.env`）

所有敏感配置均通过**环境变量**注入，仓库内不再保存任何真实密钥（启动时会强制校验，缺失即拒绝启动）：

```bash
# 复制环境变量模板并填入真实值
cp .env.example backend/.env
```

`backend/.env` 中**必须配置**（否则启动失败）：

| 变量 | 说明 |
|------|------|
| `JWT_SECRET` | JWT 签名密钥，**至少 32 字符**的随机串 |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | 数据库连接（MySQL） |
| `NAPCAT_TOKEN` | 调用 NapCat OneBot API 的令牌 |
| `NAPCAT_WEBHOOK_TOKEN` | 校验 NapCat 上报的令牌 |
| `ASTRBOT_TOKEN` | 调用 AstrBot API 的令牌（在 AstrBot 后台创建） |
| `MINIO_ACCESS_KEY` / `MINIO_SECRET_KEY` | MinIO 凭据（使用 MinIO 时必填） |

常用可选变量：`RABBITMQ_PASSWORD`、`ADMIN_INIT_PASSWORD`（初始管理员密码）、`CORS_ALLOWED_ORIGINS`、`ASTRBOT_SUMMARY_MODEL`、`FILE_DOWNLOAD_MAX_VIDEO_MB`、`JWT_REMEMBER_ME_EXPIRATION`（勾选"记住我"后的登录有效期，默认 2592000000 = 30 天）、`REDIS_ENABLED`（默认 true）、`REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD`、`REGISTRATION_REQUIRE_INVITE`（默认 false，开启后注册必须填写邀请码）、`MAIL_ENABLED` / `MAIL_HOST` / `MAIL_PORT` / `MAIL_USERNAME` / `MAIL_PASSWORD` / `MAIL_FROM` / `MAIL_SSL_ENABLED`（邮箱验证码找回密码，授权码只放本地 `.env`）。

> **图片识别（AI 摘要 / AI 分析要看图）还依赖 AstrBot 侧的两个配置**：一个主模型支持图片的配置档案（默认名 `vision`）和一个"不挂工具"的档案（默认名 `vision-task`，人格 `tools=[]`）。
> 缺了它们，图片消息的摘要会退化成「内容未知」、分析里只剩 `[图片]`。一键补齐（幂等）：
>
> ```bash
> python backend/scripts/ensure_astrbot_vision_task.py   # 之后重启 AstrBot
> ```
>
> 档案名可用 `ASTRBOT_VISION_CONFIG_NAME` / `ASTRBOT_VISION_TASK_CONFIG_NAME` 覆盖，详见 `doc/AI_SUMMARY_TROUBLESHOOTING.md` §7。

> **双层提示词（人 × 岗位）**：任务规则与输出格式由本后端 `prompts.yml` 提供（**岗位**），说话方式由 AstrBot 人格提供（**人**）。
> 用户在 AI 对话面板 → ⚙️ → 「人格与状态」里选一个人格即可，摘要 / 分析 / 群日报 / 对话全部生效；列表里能展开看人设全文与规范自检结果。
> 后端会为每个人格生成一份 `tools=[]` 的副本（避免模型去调工具把「请稍等片刻」当回答）与 `qqai-p-<slug>-text|-image` 配置档案；
> 首次启用某个人格需要重启 AstrBot（约 10–60 秒），之后切换即时生效。底座档案与系统人格名可用
> `ASTRBOT_PERSONA_TEXT_BASE` / `ASTRBOT_PERSONA_IMAGE_BASE` / `astrbot.internal-persona-ids` 调整，详见 `doc/AI_SUMMARY_TROUBLESHOOTING.md` §8。
>
> **人格库与编写规范**：人设文件放在 `doc/personas/*.md`（文件即事实来源），写法见 `doc/PERSONA_AUTHORING_GUIDE.md`；
> 应用方式 `python backend/scripts/apply_astrbot_personas.py --apply` + 重启 AstrBot，或调 `POST /api/astrbot/personas/sync` 一次同步所有副本。

> **转发到群聊**：AI 对话面板里每条消息（AI 回复与自己的发言）都能一键 **「转发到群」** ——
> 弹窗选群（可搜群名/群号，也可手填群号）、按需改内容、默认清理 Markdown 标记（QQ 不渲染 Markdown），
> 以机器人账号发出，走与群聊面板发送框相同的权限与限流（10 次/分钟、单条 2000 字，超长自动按行分段）。
> 端到端回归脚本：`node frontend/scripts/e2e-forward-to-group.mjs <JWT>`（用 mock 拦住真实发送，不会往群里发测试消息）。

> 其余业务配置（端口、路径、超时等）仍可在 `backend/src/main/resources/application.yml` 中调整。

### 4. 启动后端

```bash
cd backend
mvn spring-boot:run
# 后端启动成功: http://localhost:8081
```

### 5. 启动前端

```bash
cd frontend
npm install
npm run dev
# 前端启动成功: http://localhost:5173
```

### 6. 登录系统

- 访问 http://localhost:5173
- 初始管理员账号 `admin`，密码来自：
  - 环境变量 `ADMIN_INIT_PASSWORD`（若已设置），或
  - **首次启动日志中打印的随机密码**（形如 `【安全】已创建初始管理员账号 admin,初始密码: xxxxxxxx`）
- 也可以直接注册普通账号使用（`app.registration.enabled` 控制是否开放注册）
- **首次登录后请立即修改密码**（登录态由 HttpOnly Cookie 承载，登出会注销 JWT）

### 7. 看门狗自愈（可选，推荐长期运行）

`qqai-launcher/` 下有一套单机运维脚本（已被 `.gitignore` 忽略，不随仓库分发）：

```powershell
# 安装计划任务：登录时启动 + 每 5 分钟巡检一次
powershell -ExecutionPolicy Bypass -File qqai-launcher/install-watchdog.ps1

# 立即跑一次 / 卸载
powershell -ExecutionPolicy Bypass -File qqai-launcher/install-watchdog.ps1 -RunNow
powershell -ExecutionPolicy Bypass -File qqai-launcher/install-watchdog.ps1 -Uninstall
```

- 巡检对象：后端 `8081/api/system/health`、前端 `5173`、AstrBot `6185`
- 掉线即拉起；AstrBot 根目录按 `ASTRBOT_ROOT` → 仓库同级 `Astrbot` → 用户主目录 依次探测（避免起第二个实例导致 401）
- 通过 `wscript.exe` + `run-hidden.vbs` 静默执行，**不会每 5 分钟闪黑框**
- 运行记录：`qqai-launcher/logs/watchdog.log`（JSON 行，含每次检查结果与触发的动作）
- 实测：三进程全部杀掉后约 50 秒内恢复

## 构建部署

### 后端打包

```bash
cd backend
mvn clean package -DskipTests
# 产物: target/qq-ai-assistant-1.0-SNAPSHOT.jar
```

运行：
```bash
java -jar target/qq-ai-assistant-1.0-SNAPSHOT.jar
```

### 前端打包

```bash
cd frontend
npm run build
# 产物: dist/ 目录
```

部署：使用 Nginx 或其他 Web 服务器托管 `frontend/dist/` 目录。

### Docker 部署

```bash
# 修改 docker-compose.yml 中的环境变量
docker-compose up -d
```

## 功能模块

| 模块 | 说明 |
|------|------|
| QQ 消息管理 | 实时接收/发送 QQ 群消息，支持图片/视频/语音/CQ 码 |
| AI 智能摘要 | **按需生成**结构化摘要（标签/情感/摘要）：**单条**（消息悬停「AI 摘要」按钮）、**批量**（后台 数据维护 → AI 摘要，带参数/预估/进度/停止/每日额度）、**群日报**（聊天页顶部「今日速览」，一次调用覆盖整群一天）；消息入库**不再**自动调用 LLM（省模型额度） |
| AI 对话 | 支持多模型对话、上下文管理、人格切换；**QQ AI 自动回复**：用户中心「AI 自动回复」页配置总开关、私聊/群聊开关与群/人白黑名单（默认全部关闭，保存即生效）。私聊收到文本即回；群聊仅在成员 **@机器人** 时触发，均支持附带会话/群历史片段（RAG）；黑名单优先，白名单为空不限制 |
| TTS 语音合成 | GPT-SoVITS 语音合成，5 个音色（日/中）；按**输入文本**自动判定合成语言（含假名→ja、纯汉字→zh），角色配置的语言只作兜底；合成结果按「角色+权重+语言+语速+文本」内容寻址缓存，同一句重复朗读直接复用；长文本按句分片（默认 120 字/片）逐段合成再拼接，避免单段过长被截断 |
| 积分系统 | 积分消耗/获取/签到/阶梯折扣/tier 折扣 |
| 资金流水（后台） | 在积分流水上叠一层**模拟现金账**：订阅按套餐价计收入、退款按比例计支出、AI/TTS 按积分成本折算；含 KPI 卡、现金收支趋势/构成/类型分布三张图、现金列与类别标签，管理员可**手工记一笔**（`POST /api/credits/admin/cash`，不改积分）。现金不写库、读取时推算，改规则即改口径。导出支持 **CSV**（与表格同列，`format=csv`，上限 5 万行）与 JSON |
| 月卡订阅 | 小月卡/大月卡/ALL 全功能版，支持退款与纠纷处理；月卡每日额外积分（默认小 +100 / 大 +300）随**每日签到**发放，**双持叠加**（默认 +400）。**价格、赠送积分、每日加成都在后台「规则配置 → 会员月卡」里可改**，改完客户端订阅页与模拟现金账同步变化 |
| 管理后台（`/admin`） | 17 个懒加载子页，按 概览 / 用户 / 系统 / 积分管理 四组排列；**位置写在地址栏 `?tab=` 上**（刷新续接、可分享深链接，如 `?tab=credit-transactions&userId=5`），只加载当前页面需要的接口。统一页头 + 暗色主题 + 破坏性操作一律走弹窗确认（不用浏览器原生 `confirm`）。用户管理支持角色/状态筛选与批量启停、导出 CSV；用户积分支持层级/余额区间筛选与批量调账；系统日志支持关键字/时间范围/自动刷新/导出；媒体管理带缩略图懒加载与清理预览；数据维护支持删除备份与归档预检；**AI 摘要**独立成页；**积分规则配置**为分节导航 + 结构化行编辑器（模型费率/分析倍率/阶梯折扣不再手写 JSON）+ 未保存脏标记 + 内联校验 + **费用试算器**。系统始终**至少保留一位可登录的管理员**（最后一位的降权/禁用/删除前后端双重拦截） |
| 媒体管理 | 文件存储、清理、归档；视频原片缺失时自动落盘 QQ 缩略图作预览 |
| 运行监控 | 后台「运行指标」卡片（AI 成功率 / 入站处理 / 消息发送 / TTS 合成，30 秒刷新）；`GET /api/admin/metrics/summary` 汇总，Prometheus 抓取 `/actuator/prometheus`；失败口径为「只有 `result=ok` 算成功」 |
| 自愈运维 | 看门狗计划任务巡检 8081/5173/6185，掉线自动拉起，日志落在 `qqai-launcher/logs/watchdog.log` |
| 插件系统 | Groovy 脚本扩展 AI 回复格式化 |

## 文档

| 文档 | 说明 |
|------|------|
| [doc/README.md](doc/README.md) | **早期技术总览（2026-12-17 归档）**：仅保留历史追溯，不再作为当前事实；现行入口是根 README、CODE_WIKI、IM-CHANNEL 与站内 `/docs` |
| [doc/THESIS-GUIDE.md](doc/THESIS-GUIDE.md) | **答辩与技术细节阅读指南**（架构图/六条关键流程/两周阅读计划/常见问答/关键类索引） |
| [doc/LIMITATIONS.md](doc/LIMITATIONS.md) | **严重缺点与风险清单**（安全/数据/可靠性/官方能力/工程质量，含证据与演进建议） |
| [doc/IM-CHANNEL.md](doc/IM-CHANNEL.md) | IM 渠道接入、能力位、官方私聊和互动卡片配置 |
| [doc/CHANNEL-PARITY.md](doc/CHANNEL-PARITY.md) | **三渠道能力对照与实测记录**（含撤回/私聊/文件/转发/表情/戳一戳的真机结论） |
| [doc/OFFICIAL-ADAPTER-PLAN.md](doc/OFFICIAL-ADAPTER-PLAN.md) | 官方机器人适配批次与验收记录 |
| [doc/DIAGRAMS.md](doc/DIAGRAMS.md) | **架构与数据流图**（系统上下文/DFD/时序/状态机/ER，Mermaid） |
| [doc/PERFORMANCE.md](doc/PERFORMANCE.md) | **性能与复杂度优化**（keyset 分页 / WS 广播倒排 / FULLTEXT / 去 COUNT / 媒体去重 / 冷热分离，含实测对比） |
| [doc/CODE_WIKI.md](doc/CODE_WIKI.md) | 代码百科（包结构/类职责/接口说明） |
| [doc/DEFENSE_GUIDE.md](doc/DEFENSE_GUIDE.md) | 安全加固说明（密钥管理/权限矩阵/鉴权链路） |
| [doc/MEDIA_TROUBLESHOOTING.md](doc/MEDIA_TROUBLESHOOTING.md) | **媒体入库排查手册**（图片/语音/视频，含故障复盘与速查表） |
| [doc/AI_SUMMARY_TROUBLESHOOTING.md](doc/AI_SUMMARY_TROUBLESHOOTING.md) | **AI 摘要链路排查手册**（含故障复盘与批量补摘要方法） |
| [doc/user-manual.md](doc/user-manual.md) | 用户操作手册（2026-12-17 更新：邀请注册、找回密码、群聊、AI 与计费、订阅、五组件、官方机器人边界） |
| [doc/CONTENT_UI_UPDATE_PLAN.md](doc/CONTENT_UI_UPDATE_PLAN.md) | **系统页面与文案更新计划（C0–C4 已实施并验收，2026-12-17）**：事实漂移修复、统一用词、站内文档复核与根文档收敛，含实际验收记录 |
| [frontend/src/docs/](frontend/src/docs/) | **站内使用文档**（26 篇，四大分类：快速入门 / 使用指南 / 常见问题 / 开发文档）。访问 `/docs` 免登录可读，支持分类侧栏、页内索引、站内搜索与暗色主题；页面结构定义见 `frontend/src/docs/tree.js`，防漂移与站内链接由 `scripts/check-docs-drift.mjs` 纳入前端 guard |
| [frontend/src/docs/development/ai-summary-design.md](frontend/src/docs/development/ai-summary-design.md) | **AI 摘要实现与演进说明（阶段 0–3 已实装）**：结构化数据模型、单条/批量/群日报接口、前端交互、风控配额与后续演进 |

## 常见故障排查（五分钟定位）

出问题先按"**日志 → 数据库 → 消息队列 → 外部组件**"四层定位，每层都有明确观测点：

| 症状 | 先看什么 | 详细步骤 |
|------|----------|----------|
| 图片/语音/视频没存下来，消息显示 `[视频已过期]` 之类占位符 | 数据库 `messages.content`、后端日志关键词 `媒体下载完成`/`【DLQ】`、磁盘 `backend/uploads/images/` | [媒体排查手册](doc/MEDIA_TROUBLESHOOTING.md) |
| 消息没有 AI 摘要 / 日志刷 `【DLQ】AI分析彻底失败` | `messages.ai_summary`、日志关键词 `AI分析完成`/`AstrBot 返回错误`/`Connection refused`、`ai.analysis.queue` 深度 | [AI 摘要排查手册](doc/AI_SUMMARY_TROUBLESHOOTING.md) |
| 页面白屏、接口 401/403 | 后端日志与浏览器控制台；确认登录态（`qqai_token` Cookie）与接口权限矩阵 | [doc/DEFENSE_GUIDE.md](doc/DEFENSE_GUIDE.md) |
| 消息完全不入库 | NapCat 是否运行（6100）、`NAPCAT_WEBHOOK_TOKEN` 是否与 NapCat 配置一致 | [doc/README.md](doc/README.md) §常见问题 |

> 排查要点：**先对时间线**（哪次改动/组件升级之后开始出问题），再按上述分层看日志；后端建议以 jar 方式常驻并把日志重定向到文件（见媒体手册 §5）。

## 常用端口

| 服务 | 端口 |
|------|------|
| 前端开发服务器 | 5173 |
| 后端 API | 8081 |
| MySQL | 3306 |
| RabbitMQ | 5672 (AMQP) / 15672 (管理) |
| MinIO | 9000 (API) / 9001 (Console) |
| NapCat | 6100 (OneBot API) / 6099 (WebUI) |
| AstrBot | 6185 |
| GPT-SoVITS | 8000 |

## 项目亮点

1. **多模型 AI 对话** — 支持自定义 API Key 和模型，按 tier 阶梯计费
2. **异步消息处理** — RabbitMQ 解耦 AI 分析、媒体下载、语音转码等任务（含重试与死信兜底）
3. **完整的订阅体系** — 月卡叠加、按比例退款、自动过期扫描
4. **Groovy 插件引擎** — 运行时动态加载 AI 回复格式化插件
5. **安全加固** — 密钥全部环境变量化并启动强校验、JWT 走 HttpOnly Cookie、接口权限矩阵（管理端收口 ADMIN）、SSRF/越界/防伪造 CQ 码防护
6. **可运维性** — 媒体与 AI 两条链路都有独立排查手册（五分钟四步定位），关键失败点日志可直接指到根因
7. **NapCat 协议封装** — 完整的 OneBot 11 协议支持
8. **Flyway 数据库版本迁移** — 规范的 schema 演进
9. **站内文档体系** — 26 篇结构化文档（快速入门 / 使用指南 / 常见问题 / 开发文档），免登录可读，支持站内搜索、页内索引与暗色主题
10. **可观测的登录页** — 登录页直接展示 NapCat / AstrBot / GPT-SoVITS 的实时状态灯，机器人掉线一眼可见（进程级检测）
11. **看门狗自愈** — 计划任务每 5 分钟巡检后端/前端/AstrBot，掉线自动拉起；`wscript` + VBS 静默执行，无窗口闪烁，实测三服务全挂 50 秒内恢复
12. **指标与链路追踪** — Prometheus 指标 + 业务计数器/Timer（P50/P95），`X-Trace-Id` 贯穿 inbound → AI → 回复，后台「运行指标」四张卡可直接演示

## 运维与可观测性（2026-12-07 ~ 12-13）

| 事项 | 做法 | 验证 |
|------|------|------|
| 长驻进程自愈 | 计划任务 `qqai-watchdog` + `watchdog-qqai.ps1`，5 分钟巡检 8081/5173/6185，异常即重启 | 手动杀掉三个进程，50 秒内全部恢复，日志可见 `actions` |
| 计划任务闪黑框 | Task Scheduler 先建控制台、`-WindowStyle Hidden` 来不及生效；改用 `wscript.exe` 执行 `run-hidden.vbs`（`Run(cmd,0,True)` 隐藏等待并透传退出码） | 全程无窗口，任务结果能反映子进程失败 |
| 指标暴露 | `micrometer-registry-prometheus`，`/actuator/prometheus` 仅本机回环或 ADMIN 可读 | `curl 127.0.0.1:8081/actuator/prometheus` 可见 `qqai_*` |
| 业务指标 | `qqai.inbound`、`qqai.ai.chat`（provider/result）、`qqai.reply.send`（channel）、`qqai.tts.queue` / `qqai.tts.synthesize`，含 P50/P95 | 后台「运行指标」与 summary 接口数字一致 |
| 失败口径 | 只有 `result=ok` 计成功，`timeout/error` 均计失败（否则 TTS 排队超时会显示 100% 成功率） | `AdminMetricsControllerTest` 覆盖 |
| 链路追踪 | `TraceIdFilter` 为每个请求生成/透传 `X-Trace-Id`，日志 pattern `[%X{traceId:-}]`，响应头回传 | 同一 traceId 串起 inbound → ai.chat → reply.send |

## 近期工作总结（2026-09-15 ~ 09-16）

> 一轮集中的**稳定性 + 体验**改造：修掉 4 个导致功能不可用的链路故障、补齐安全整改收尾、重做文档与登录两个页面体系、清理 12 个前端缺陷，新增 24 篇站内文档。下面每一条都可在代码、日志或界面中复核。

### 一、消息与媒体链路

| 故障 | 根因 | 处置 | 复核方式 |
|------|------|------|----------|
| 视频全部存不下来 | QQ 只保留视频缩略图、原片直链过期；取源被"仅允许 uploads 目录"拦住；`get_file` 分支从未走到 | 三级取源（CQ 直链 → NapCat `get_file` → 缩略图兜底）+ 可信来源标记 + 已知媒体路径白名单 | 实测落盘 `.mp4`（`messages.id=84852`）与缩略图兜底 `<uuid>.png`（68KB） |
| 媒体失败后无提示 | 重试 3 次耗尽直接丢弃 | DLQ 兜底写占位符，前端展示"仅预览/已过期" | 见[媒体排查手册](doc/MEDIA_TROUBLESHOOTING.md) |
| 队列被自动摘要灌爆 | 每条消息入库即投一次 LLM 调用（实测单队列积压 149~170 条） | **移除入库自动投递**，摘要改为按需 | 60 秒窗口：新到 75 条消息，队列恒为 0、无新增摘要 |

### 二、AI 能力

- **AI 摘要全量失败** → 三处修复：响应按 SSE 流解析（`data:{"type":"plain"}`）、请求补必填 `username`、显式拒绝 `status=error`/`retcode!=0`（避免把报错文案当摘要写库）。验证：`messages.id=84972` 结构化摘要落库。
- **群类型识别恒返回"其他群 / 置信度 0%"** → 该服务自写了一套 AstrBot 调用（缺 `username` + 未解析 SSE），改为复用 `AstrBotService.chat()`；同时**改为识别成功后才扣积分**、失败结果不进 24h 缓存。验证：同一群识别为 `HOBBY 0.82`（16.4s）；空群返回 `RECOGNITION_FAILED` 且无积分流水。
- **摘要触发方式**：入库自动摘要已移除，保留管理员批量入口 `POST /api/messages/process`；完整的单条按需 / 批量工具 / 群日报方案见[设计稿](frontend/src/docs/development/ai-summary-design.md)。

### 三、安全与权限（收尾）

密钥全部环境变量化并在启动时强校验；初始管理员密码随机化（可用 `ADMIN_INIT_PASSWORD` 指定）；订阅购买改为"待管理员确认"；媒体不再公开（改 Cookie 鉴权）；组件启停 / 头像 / 人格写操作收口 ADMIN；WebSocket 握手 token 校验 fail-closed；登录限流 5 次/分钟 → 429；本地 git 历史已清洗。

本轮新增：**管理员重置密码** `POST /api/admin/users/{id}/reset-password`（重置后 `tokenVersion+1` 使该用户旧会话立即失效，写审计日志）+ 后台「用户管理」按钮，打通"忘记密码"闭环。

### 四、积分与订阅

- 月卡每日额外积分**从"登录静默发放"改为"随每日签到发放"**：小月卡 +100、大月卡 +300、**双持叠加 +400**；签到记录存合计值，流水分两笔（`SIGN_IN` 基础分 + `MONTHLY_CARD_DAILY` 月卡加成）便于审计；识别/发放失败不再扣费。
- **双持展示修正**：`ALL`（全功能版）徽章与方案名使用蓝色；权益文案合并为「11000 积分基础 · 每日签到额外 +400（小100 + 大300 叠加） · 全模型支持」。
- 购买与管理员补单不再"即发"首日积分，权益口径统一为"签到发放"。

### 五、前端缺陷修复（17 项）

| 缺陷 | 说明 |
|------|------|
| 登录页信息量少、空旷 | 改为双栏：左侧品牌 + 能力清单 + **实时组件状态灯**（NapCat / AstrBot / GPT-SoVITS），右侧登录卡；窄屏自动退回单卡 |
| 无「记住我」 | 新增勾选：30 天（`JWT_REMEMBER_ME_EXPIRATION` 可配）／不勾选 24 小时；实测 Cookie 有效期 30.00 / 1.00 天 |
| 无「忘记密码」入口 | 登录页入口 + 弹窗指引，配合上节的重置密码接口形成闭环 |
| 暗色主题缺失 | 登录页 / 文档页 / 用户菜单弹层全套适配；`color-scheme` 改为跟随应用主题（原生控件不再跟随系统） |
| 用户菜单主题开关被删 | 装回「深色模式 / 浅色模式」；并修掉弹层 `Teleport` 到 body 后拿不到主题变量、**暗色下永远白底**的老问题 |
| 群类型弹窗高亮不跟随 | 高亮与对勾绑在"已保存类型"上（点别的卡片不动），改为跟随待保存选择；卡片行高等高 |
| 订单页"暂无订单数据" | 三个页面共用筛选状态，从退款审批/纠纷处理切回时残留 `PENDING_REFUND` 过滤 → 切回时用快照还原本页筛选 |
| 纠纷处理提示"失败" | 提交成功后引用了不存在的变量 `action` → ReferenceError 被 `catch` 吞掉，管理员会误判失败而重复提交 |
| 图标空白/畸形 | `check-circle`、`config` 图标根本不存在；`coin` 用三个同级元素共享一个 `v-else-if`（只渲染第一个 → 实心圆点）；密码框"眼睛"路径圆心写错（渲染成唱片状） |
| 按钮文字不可读 | 订单页「申请退款/纠纷申诉」浅琥珀字叠橙底 → 改黑字 |
| 文档页滚轮失效 | ① 重写时丢了自身滚动容器（全站 `html/body` 被锁 `overflow:hidden`）；② 搜索遮罩是固定定位层，滚轮链落到被锁的 document；③ Esc 关闭后输入框仍聚焦，再输入不弹面板 |
| `style.css` 模板残留 | Vite 脚手架的 `#app { text-align:center }` 被全站继承（文档页侧栏/标题被居中）、`h1 { font-size:56px }` 等 296 行演示样式 → 精简为约 45 行基础样式 |
| **暗色模式只做了一半** | `html/body` 与聊天区、用户中心、积分订阅等页面大量写死 `#fff`/`#f5f5f5`/`#333`/`#e8e8e8` → 统一替换为主题变量（**保留原值作 fallback**），并补上渐变卡片、浅底徽章的暗色变体。复检结果：**20 个页面状态 0 处浅色残留、7 个页面 0 处低对比度文字** |
| **群聊消息气泡暗色下仍是亮块** | `.message-left` 写死 `#f1f3f4`（不在第一版映射表内）→ 暗色下改为 `#16213e` 深底亮字，浅色主题保持原值；同批修掉消息/媒体卡片、富文本分段提示块，以及 AI 对话输入区的模型选择条（浅色渐变）、"当前会话使用"提示块、禁用态发送按钮 |
| **点主题按钮像"重新加载"** | `useTheme()` 每次调用都 `ref('light')` **新建独立状态**：在用户菜单里切换时只有菜单自己那份变了（并写 `<html>` class），而 App.vue 根节点仍挂 `theme-light` —— CSS 变量正是定义在根节点上，于是整页变量没跟着切、视觉上像闪烁/重刷。改为**模块级单例**后，实测切换瞬间 html 与根节点同步为 `theme-dark`、`--bg-primary` 立即生效，`window` 标记未丢、`framenavigated = 0`（确无整页重载） |
| **图片预览的 ←/→ 切换不生效** | `useImagePreview` 本身已实现左右切换（键盘 + 箭头按钮 + 计数），但聊天消息点击图片时**只传了单张 URL** → `imageList` 恒为 1 项，`goPrev/goNext` 直接 return。改为在 `ChatInterface` 汇总当前会话已加载消息的全部图片（新增 `utils/messageParser.extractImageUrl`）并通过 `gallery` 传给 `MessageContent`；媒体库两处（后台 / 个人中心）本已传整组图。实测：灯箱显示 `2 / 4`、←/→ 与箭头按钮均生效、Esc 关闭正常 |
| **灯箱一旦失败就永久卡在"图片加载失败"** | `loadFailed` 只在 `@load` 里重置，而失败后 `<img>` 被 `v-if` 移除、再也不会触发 `load` → 一张图失败后，后面每张都显示失败、左右切换也救不回来。改为**监听 `currentUrl` 变化时重置失败态**，并补上「重试」按钮与原因提示（可能已过期/未缓存/文件被清理）；同时 `MessageContent` 的图片在本地文件加载失败时**自动回退到 QQ 原始链接**，灯箱拿到的是当前实际显示的地址 |

### 六、文档体系（重做）

- 站内 `/docs` 从 10 篇零散页面重做为 **24 篇 / 4 大分类**（快速入门 / 使用指南 / 常见问题 / 开发文档）：索引页卡片 + 三栏阅读页（分类侧栏 + 正文 + 页内索引）+ 站内搜索 + 全套暗色 + **免登录可读**。
- 删除 3 篇与代码不符的旧页（`/help`、`/ai <内容>` 等后端并不存在的命令，以及不存在的"插件管理"菜单）。
- 仓库侧新增/更新：[媒体排查手册](doc/MEDIA_TROUBLESHOOTING.md)、[AI 摘要排查手册](doc/AI_SUMMARY_TROUBLESHOOTING.md)、[AI 摘要实装方案](frontend/src/docs/development/ai-summary-design.md)。

### 七、待办与遗留（2026-12-16 核对）

- **本轮已闭环**：官方群网页发图片/文件（单文件 ≤5MB；图片支持被动回复，文本另发一条，文件为主动上传后发 `msg_type=7`；超限提前 400、业务失败透出可读原因）；官方被动回复窗口与主动消息频控本地建模（源消息接收时间记录、重启回查入库 `serverRecvMs`/`sendTime`、60 分钟窗口、Bot/单群每分钟与单群每日配额，发送前拦截并提示）；TTS 在合成、复制与上传前先做归属/窗口/配额预检；`ChatInterface.vue` script 已从约 1800 行拆成 5 个 composable，模板与暖砂样式不变，新增 `check-chat-composables.mjs` 防回退。
- **仍需真实环境联调**：官方出站图片/文件与窗口/频控已通过单测、mock 官方 HttpClient、出站服务测试与只读浏览器夹具；真实官方群的发送/错误码映射尚需线上 AppID/Secret、IP 白名单与真实群成员触发（本机未使用真实群写入）。
- **官方渠道**支持个人中心的 OpenID 私聊收件箱、附件、AI 草稿、按联系人自动回复和指令菜单。官方群可合并分享文字，收到回执后可尝试撤回刚发送的群文字。其他成员撤回同步、原生合并转发发送、表情回应和戳一戳仍未接入。实际送达以平台回执为准。
- **AI 摘要**：阶段 0–3、标签点击搜索、后台摘要设置、群日报定时生成与手动推送均已实装（见 [ai-summary-design.md](frontend/src/docs/development/ai-summary-design.md)）。
- **已闭环（原遗留清单，逐项核对）**：① 媒体过期占位符已与「已删除」区分展示；② 绑定 QQ 弹窗文案已改为「机器人向该 QQ 发私信验证码」；③ 双持折扣按接口下发 `all_tier_discount` 展示（不再写死 8 折）；④ `CORS_ALLOWED_ORIGINS` 已由 `application.yml` 环境变量占位接管；⑤ 摘要由 `aiSummaryView` 结构化渲染，不再把 JSON 原样贴进气泡。
- **NapCat 登录态**：`/api/system/napcat/login-status` 已改走 OneBot `/get_login_info`（权威 `loggedIn/qq/nickname`），不再恒为 false；登录页端口状态灯仅表示进程存活，不代表 QQ 已登录。

### 变更时间线

| 日期 | 变更 |
|------|------|
| 2026-09-16 | 登录页改版（双栏 + 实时状态灯）、记住我、忘记密码与管理员重置密码、暗色适配；用户菜单主题开关装回；`/docs` 免登录可读 |
| 2026-09-16 | 月卡每日积分改为随签到发放（双持叠加 +400）；移除消息入库自动摘要；修复群类型识别恒失败 |
| 2026-09-16 | 站内文档体系重做（24 篇 / 4 分类 / 搜索 / 暗色）；清理 `style.css` 模板残留；文档页滚轮与对齐修复 |
| 2026-09-16 | 10 项前端缺陷修复（订单页筛选残留、纠纷提交误报失败、图标缺失/畸形、按钮字色、群类型弹窗高亮等） |
| 2026-09-15 | 修复视频无法入库（三级取源 + 缩略图兜底）；修复 AI 摘要全量失败（SSE / `username` / 错误响应过滤） |
| 2026-09-15 | 安全整改：密钥移出仓库并强制校验、默认管理员密码随机化、订阅待确认、媒体不再公开、权限矩阵收口；git 历史清洗 |
| 2026-09-15 | 管理后台从 4600 行单文件拆分为 1 个壳 + 13 个懒加载子页；修复登录后白屏与共享样式失效 |
| 2026-09-19 | 系统管理中心整体升级：位置改由地址栏 `?tab=` 承载（刷新续接 + 可分享深链接）、首屏只加载当前页面接口、14 个页面统一页头与暗色主题、破坏性操作全部走 ConfirmDialog；**AI 摘要**独立成页；数据概览接入 7/30/90 天全局时间范围与现金/积分 KPI；用户管理/用户积分支持筛选排序、批量操作与 CSV 导出；系统日志支持关键字/时间范围/自动刷新/导出；媒体管理带缩略图懒加载与清理预览；数据维护支持删除备份与归档预检 |
| 2026-09-20 | 适配 AstrBot 4.28.1：模型列表改从 `cmd_config.json` 读取、并以 `config/abconf_*.json` 档案兜底（4.28 已移除 `/api/v1/models`，实测 404）；对话模型选择补上 `selected_provider`/`selected_model`（4.28 只认这两个字段，此前传 `model` 等于选择被静默忽略）并做模型存在性校验，避免无效 provider 让 AstrBot 直接报错；AI 对话设置里的「已配置的模型」改为展示 AstrBot 真实配置（此前只有在本对话框手填提供商 Key 后才有值，导致 AstrBot 里 27 个模型却显示"暂无模型"）；修复新增提供商表单中「确定 / 取消」被 flex 压到 36px、中文竖排换行的按钮 bug |
| 2026-09-24 | 修复「普通用户无法登录 QQ」：机器人登录二维码三入口（`/api/system/napcat/{qrcode,qrcode-path,qrcode-image}`）此前被批次 A 收成 `ROLE_ADMIN`，普通用户 403 导致扫码登录不可用；现放宽为**登录即可读**（`authenticated()`，匿名仍 401），前端用户菜单与 `LoginModal` 的二维码区对所有登录用户开放；组件启停仍保持管理员专属 |
| 2026-10-28 | 修复「AstrBot 里选了 DeepSeek、实际按 SiliconFlow 计费」：人格/视觉配置档案生效时后端跳过了 `selected_provider`/`selected_model` 下发，AstrBot 4.28 遂回落到档案主模型（本项目各档案主模型均为 SiliconFlow；删掉 SiliconFlow Key 后表现为 401 `code 30014 Token is invalid`）。现在**文本对话一律按所选模型下发**，带图仅在所选模型无 `image` 模态时让位视觉档案；显式选了配置里已不存在的模型会明确报错而不再静默换厂商计费；摘要链路 `astrbot.summary-model` 同样补上这两个字段（此前只写 `model`，等于没配）。配置读取收敛到 `AstrBotModelSelector`（按 mtime 缓存），新增 6 项单测 |
| 2026-10-28 | 管理后台新增「AstrBot 配置」页（共 15 页）：**摘要模型**可选择并立即生效（运行时配置，重启后仍保留）；**提供商**显示 Key 缩写（`sk-epz…huf`），支持新增/编辑（Key 留空=不改）/删除（有模型引用时拒绝）；**模型**支持按来源筛选、启停、新增（含视觉模态）/删除；**配置档案**支持「同步全局提供商」先预检再应用，底座档案禁止删除。全部走 AstrBot 开放 API 实时热重载并记审计日志；同时修掉「后台设置的值重启后丢失」（`ConfigService.getEffectiveValue` 回读覆盖文件）。实测：摘要 200 且 `provider_stats` 落到 deepseek、提供商/模型增删改查闭环、12 份档案同步为 29 模型/2 来源（应用前已备份 `data/config`） |
| 2026-10-28 | 重做对话记忆：会话键从「群号(@人格)」改为「网页对话 id + 人格」，修复三件事——①**未选群也能记住**（此前 groupId 为空时每轮随机 session）；②**点「新对话」真正重置模型记忆**（此前同一个群共用一段记忆）；③**删除对话时连带删除 AstrBot 侧记忆**（`conversations` / `platform_message_history` / `platform_sessions` 精确匹配，best-effort，不误伤别的会话；AstrBot 开放 API 无 data scope，实测 403，故直连其 SQLite）。顺带删掉一个**死字段**：实测 AstrBot 不消费请求体里的 `context`（新 session 只传它仍不知道历史），只保留本地列表用于上下文计费，每请求少传 1–3KB；人格键沿用 `slug`（本身自带短哈希，如 `p_1b3b5f4`）并加空值兜底，保证换人格必然换会话。实测：同对话「我叫何彦珏」→追问「何彦珏」、新对话→不知；后端重启后仍记得「雪球」；删对话返回 `memoryCleanup={conversationsDeleted:1, historyDeleted:6, sessionsDeleted:1}` 且目标行清零、其它会话不受影响 |
| 2026-10-28 | 清理 AstrBot「数据与日志 → 对话」膨胀：摘要/分析原先**没有显式 session_id**（有档案时才给），AstrBot 会自造随机会话且事后无法定位清理——实测累积 198 条摘要 + 50 条分析记录。现在这两类一次性调用**始终**显式建 `qqai-<uuid>` 会话并在调用结束（含失败）即删三张表记录；同时一次性清掉历史遗留（测试用 memprobe/qqai-probe/10001/persona-check 等 26 条 + 摘要/分析 248 条），353 → **79** 条（只剩真实网页对话 78 + 1 条无法识别的用户名）。实测：再触发摘要与群分析，会话/历史/平台会话三项计数**零增长** |
| 2026-10-28 | 补干净净根因残留：AstrBot 是**回复之后才异步落库**会话的，接口内即时 purge 偶尔扑空（实测泄漏过一条 20:20 的分析会话）。新增①`@Scheduled` 每 2 分钟清扫「摘要/分析」一次性会话（判定：user 为 summarizer/analyzer，或 session 形如 `qqai-<uuid>`；真实网页对话 `qqai-conv_*`/裸 uuid 不动）；②手动接口 `POST /api/admin/astrbot/config/sessions/cleanup`（ADMIN，返回三张表删除计数）。验证：手动接口清掉泄漏行 80→79；再跑 `/analyze` 与 `/analyze-selected` 各一次，10 秒与 140 秒后计数都保持 79（即时删已生效，定时任务兜底）。另澄清「无标题对话」：走 AstrBot 开放 API 的会话不会自动起标题（标题由它自家 WebChat 生成），现在一次性的不会残留；真实网页对话若在 AstrBot 后台查看仍可能显示无标题，需要的话可把本项目的会话标题同步写过去 |
| 2026-10-28 | 按用户选择（方案 A）调整分析对话策略：**保留**「选择分析维度」产生的 AstrBot 对话并**自动补标题**（`群分析 · <维度> · <群名> · MM-dd HH:mm`，因 AstrBot 回复后才异步落库，写入带 1s/2s×15 重试），保留 30 天后随定时清扫移除；后台批量摘要仍按一次性会话用完即删（不占对话列表）。实测：`/analyze` 与 `/analyze-selected` 各触发一次，两条记录均带正确标题留存，跨两个 2 分钟清扫周期仍在；随即触发摘要后计数不变（360→364 只增摘要自己的历史，会话数 2 不变）。单元测试改为覆盖「摘要删/过期分析删/近期分析留/真实会话留」与「补标题只写目标会话」 |
| 2026-10-28 | 组件插件化 Phase 1（编排收口）：新增 `com.qqai.component`（描述符/注册表/状态机/`SupervisedRuntime`/`DetachedLauncherRuntime`/`ComponentOrchestrator`/健康巡检）与统一 API `GET /api/system/components`、`POST /{id}/start|stop`（ADMIN；旧端点委托兼容）。三份启动编排（PluginEnsureService、SystemController.start-all、前端 useAutoStartAfterLogin）合并为一份；前端组件页与自动启动改为接口驱动，不再维护 COMPONENTS 常量与 6 个启停布尔。进程语义：AstrBot/GSV 走受管子进程（日志重定向 `logs/components/<id>.log`、启动等待就绪、停止只杀自己的进程树），NapCat 保留提权 launcher + 进程名/端口停止；状态落 `backend/data/components-state.json` 并支持后端重启后 adopt。实测：`/api/system/components` 返回三组件 RUNNING；停 AstrBot 后以其受管方式重启成功（pid=41076、日志可见、`/api/v1/provider-sources` 200）；启动失败/超时/外部停止需 force/连续 3 次探测降级均有单测；旧 `/api/system/component-status` 响应不变 |
| 2026-10-29 | 组件插件化 Phase 2a（对话契约）：新增 `capability.chat`（ChatProvider/ChatRequest/ChatReply/ChatPurpose）与 `adapter.chat.AstrBotChatAdapter`，把 `/send` 原先散在 Controller 里的「请求组装 + 人格档案 + 模型下发 + 会话键 + SSE 解析」整体下沉；新增 `AstrBotMediaSupport` 统一多模态图片上传/路径解析（主聊天与分析链路的同名私有方法改为委托）。Controller 只保留权限/会话落库/计费/插件链/响应组装，模型不存在时仍返回 400（适配器抛 BizException）。实测：同对话先记「7391」再追问返回「7391」（会话键与记忆链路未变），AstrBot `provider_stats` 两条均为 `deepseek/deepseek-flash completed`；新增适配器/多模态单测 7 项，全量测试全绿 |
| 2026-10-29 | 组件插件化 Phase 2b（分析链路收口）：`/analyze`、`/analyze-selected` 的请求组装/视觉档案回退/一次性会话/SSE 解析全部改走 `ChatProvider`（`ChatPurpose.ANALYSIS`）；分析标题由适配器在收到回复后异步写入 AstrBot `conversations.title`（带重试），控制器只保留 prompt 渲染、JSON 清理、插件链与计费。适配器对分析链路的模型策略保持宽松（模型不存在只告警并让档案模型兜底，不像聊天那样 400）。实测：`/analyze` 200 且 AstrBot 出现标题「群分析 · 群聊速览 · 群名 · 10-29 19:23」；`/analyze-selected` 200；适配器新增分析会话/标题/宽松模型 3 项断言，全量测试全绿 |
| 2026-10-29 | 组件插件化 Phase 3（IM 契约）：新增 `capability.im`（ImGateway/ImSendResult/ImUploadResult）与 `adapter.im.NapCatImAdapter`，把 GroupController、SystemController、UserProfileController、OutboundMediaService、MessageService、QqVerificationService 的出站/登录调用从 `NapCatService` 切到 `ImGateway`；webhook 事件处理与媒体/转发工具（getFile/forward 解析）仍留在 NapCatService，本期不动。发群/私聊/上传群文件结果改为与实现无关的 record，适配器只做委托与转换。新增适配器单测 3 项；NapCat 二维码权限回归（4 项）仍全绿 |
| 2026-10-29 | 组件插件化 Phase 4 + 收尾文档：新增 `capability.tts`（TtsProvider）与 `adapter.tts.GptSovitsTtsAdapter`，SystemController 的 /tts、/tts/characters、/tts/switch-character 改走接口；新增 `frontend/src/docs/development/plugin-architecture.md`（分层/描述符/状态机/故障注入/回滚）。TTS 适配器单测覆盖透传与健康探测；四阶段（组件编排、对话、IM、TTS）全部落地 |
| 2026-10-29 | NapCat 登录态与组件重启：`/api/system/napcat/login-status` 改为走 OneBot `/get_login_info`（权威判据，返回 `loggedIn/qq/nickname`；旧实现依赖配置文件/未公开 WebUI 端点，已登录时会误报 false）；QQ 登录面板登录成功后显示「已登录 昵称 + QQ」并停止轮询二维码，新增「重启 NapCat」按钮（含确认，会断开登录）；组件页每个组件也增加「重启」按钮；新增 `POST /api/system/components/{id}/restart`（ADMIN，审计 COMPONENT_RESTART）。同时修正编排器停止/重启的校验：停止超时端口仍可访问 → FAILED 并报错，重启前确认已停止，按端口兜底杀进程后再用 Stop-Process 重试。实测：login-status 返回 `qq=2488130337, nickname=陰陽`；重启 AstrBot 进程由 13928 换成 18200（端口监听 PID 11636），状态 RUNNING |
| 2026-10-29 | 组件启停安全加固（真机故障注入）：①**端口被陌生进程占用**时 `start` 返回 409「端口已被其他进程占用」，不再把对方进程误认领为 RUNNING；②健康巡检不再把 STOPPED 状态自动改成 RUNNING（避免假健康）；③`STOPPED` 状态下端口被占用时 UI 不再显示「停止」按钮（防止误杀陌生进程）；④`stop` 在进程树 kill 后**始终**复查端口，若 AstrBot 的 python 孙进程脱离进程树残留则按端口清理（taskkill + Stop-Process 兜底）；⑤停止超时且端口仍可达 → FAILED+502，不再假报 STOPPED。实测：占位 6185 启动 → 409 且占位进程存活；停止 AstrBot 后进程树（cmd/astrbot/python/监听 PID）全部消失、端口释放；全量测试 364 项全绿 |

| 2026-12-16 | 媒体永久“下载中”修复：测试上下文关闭 RabbitMQ 监听器避免抢占运行中后端任务（`app.rabbit.listeners-auto-startup=false`）；媒体下载并发提升至 4×prefetch 2；新增 `MediaPendingRecoveryService` 超时重入队/过期占位及 `message_update` 广播，线上 883 条遗留清零；`MediaPendingRecoveryServiceTest` 5 + `RabbitMQConfigListenerTest` 2，全量 665 项 |
| 2026-12-16 | 找回密码：`/reset-password` 两步页面 + QQ SMTP 6 位验证码（10 分钟、BCrypt 哈希、最多 5 次、tokenVersion+1 全端下线、IP/邮箱限流、防账号枚举），Flyway V4；计划任务统一 `wscript + run-hidden.vbs` 隐藏启动修复每 10 分钟闪 cmd 窗口；`PasswordResetServiceTest` 8 |
| 2026-12-16 | 外观设置：`useTheme` 拆分偏好（浅色/深色/跟随系统）与实际主题，默认跟随系统、系统切换实时响应、跨标签页 storage 同步并兼容旧 `app_theme`；用户菜单新增三选一入口，Playwright 12/12，guard/build 通过 |
| 2026-12-16 | 文档核对：README「待办与遗留」按代码现状更新（原 5 处口径问题与 NapCat 登录态均已闭环），`doc/MEDIA_TROUBLESHOOTING.md` 补测试隔离/并发/补偿手册 |
| 2026-12-16 | UI 暖砂皮肤（Claude Warm）：新增 `styles/tokens.css`、`base.css`、`claude.css`，外观设置增加「暖砂 / 经典蓝」风格切换（默认暖砂、跟随系统/明暗逻辑不变、跨标签页同步）；登录页去紫粉渐变改暖纸分栏，主工作台侧栏/气泡/输入区/回复引用/转发/AI 摘要统一暖中性与陶土强调色，AstrBot、用户中心、积分订阅、后台与文档同步换肤；聊天输入占位符精简防折行；新增 `check-ui-theme-tokens.mjs`（0 裸 hex/0 渐变 + AA 15 组对比度）纳入 guard；Playwright 16/16、后台 15 页暖砂暗色体检通过 |
| 2026-12-16 | 后台暖砂完善 + 组件收口：配置管理页重构（双栏目录、搜索/筛选、按组编辑、未保存脏态与校验、只提交改动字段、密钥留空不改）；顶栏组件健康改为按 `/api/system/components` 动态统计；组件控制页修复知识库状态拆包并增加按群补索引；Embedding sidecar 注册为第 5 个组件（`auto-start` 可通过环境变量覆盖、无 WebUI 隐藏入口、知识库按 sidecar 实际运行性显示混合召回/关键词兜底），watchdog 默认不再抢启停权；新增组件描述符与 `autoStart` 透传回归，后端全量 667 项（666 通过 + 1 跳过）0 失败，前端 guard/build/budget 与 15 页深色回归通过 |
| 2026-12-16 | push +1+2+3：官方群出站图片/文件接通（5MB 渠道上限、能力位 `fileSend/maxUploadMb` 动态下发、失败原因透出）；官方被动 60 分钟窗口 + 主动频控本地策略与网关准入（`OfficialMessagingPolicy`，环境变量可调）；`ChatInterface.vue` 拆为 `useChatMessages/useChatDigest/useChatSearch/useChatComposer/useChatSelection`，新增组合守卫与只读浏览器回归；官方通道定向/策略/出站媒体单测补齐，文档同步 |
| 2026-12-16 | 官方 TTS / 出站提示加固：TTS 在调用 GPT-SoVITS 合成、复制群媒体与上传前校验被回复消息归属、被动窗口与主动配额，命中直接返回可读原因（不消耗合成/上传，控制器按失败退还积分）；出站媒体先判断渠道上限再判断通用 20MB，官方超大文件提示 5MB；新增 `OfficialTtsServiceTest` 2 项与 `OutboundMediaServiceTest` 1 项，后端全量 691 项（690 通过 + 1 跳过） |
| 2026-12-17 | AstrBot 模型下拉 UI 优化：用 `ModelPicker.vue` 替换原生 select，改为按提供商分组 + 搜索过滤 + ↑↓/Home/End/Enter/Esc 键盘操作 + 选中/缺失模型提示；暖砂浅/深色令牌 AA 对比度与 390px 移动端边界自适配；Playwright 24/24（含只读/mock `/api/astrbot/set-model`），guard/build/budget 通过（入口 55.63KB） |
| 2026-12-17 | 内容与文案 C0–C2：密码/邀请码/找回密码/官方渠道/五组件自动启动/积分订阅与人工收款说明统一；补齐后台邀请码与组件状态口径；页面文案防漂移守卫从 6 条规则扩到 7 条，增加旧「人设 / 智能体」拦截；剩余用户可见文案统一为人格与 AI 助手 |
| 2026-12-17 | 文档 C3–C4：26 篇站内文档逐篇复核，重写入门、账号、AI、积分订阅、FAQ 与开发运维文档；新增 `check-docs-drift.mjs` 检查旧口径、frontmatter、26 篇映射与 85 个站内链接；`doc/README.md` 归档、`doc/user-manual.md` 与 README 索引对齐；后台备份目录文案改为 `data/backups/`，文档阅读器修复表格与长行内代码窄屏溢出；guard/build/budget 与 Edge Playwright 26 篇文档回归通过 |
| 2026-12-17 | 用户体验与回归收口：图片预览修复图库 URL 归一化/非图片混入与索引错位；媒体管理单图预览按自己的分页粒度定位；实际用户菜单的 SnowLuma 状态实时刷新；登录/注册草稿不再落盘密码并清理旧敏感草稿；套餐读取失败不再回退过期本地价格，订单读取失败不再伪装空态；人工确认收款文案改为「申请购买 / 提交购买申请」并明确不会在线扣款；AI 会话列表/切换/新建失败保留现场并可重试，修复新对话把 DOM 点击事件当 title；后台导航改原生按钮支持键盘与焦点环，17 页纳入外壳/暗色检查并修复 IM 接入页暗色提示对比度。新增浏览器回归脚本；`guard/build/budget` 通过（入口 56.54KB），后台外壳 20/20、键盘 7/7、17 页暗色扫描通过；未改 Java。 |
| 2026-12-17 | V5 计费与回复一致性：新增 `user_credit.frozen_balance` 与 `credit_reservation`（HOLDING → SETTLED / RELEASED）；`/send`、`/analyze`、`/analyze-selected` 改为模型调用前预授权冻结可用额，按实际用量/确定报价结算成功后才交付并保存真实回复/分析，模型或处理失败只解冻不产生消费流水、不留下可免费重读的助手回复。聊天按预估×4 尝试冻结（上限可用额），实际超出先补收剩余可用，仍不足才平台吸收并记 `/WAIVED`；分析按确定报价整额冻结。悲观行锁防并发超卖/重复结算，管理员调账、退款扣回和其它消费同样受冻结额约束；过期租期默认 15 分钟定时回收。全量后端 707 项（706 通过 + 1 跳过，0 失败/错误），新增 11 项账本/并发 + 5 项控制器顺序测试；前端 guard、build、budget 通过。 |
| 2026-12-17 | 成本风控与 BYOK 第二阶段（V6）：`/send`、`/analyze`、`/analyze-selected` 共用本人提供商 + 完整 Key 判定，命中返回 `billing=byok,cost=0` 且无冻结；新增 V6 报价影子成本列与日汇总索引、`CreditRiskService` 全站/单用户日吸收额熔断（429 `AI_COST_GUARD_OPEN`，阈值环境变量，新付费调用才受限）、实际/实收/吸收分页审计与 `qqai.credit.*` 提交后指标；管理员免费/配额/封顶计入计划内赠送不混坏账。后台用户积分增加 AI 成本风控卡与流水跳转；管理员只读摘要/事件 API 完成权限回归。全量后端 713 项（712 通过 + 1 可选 Redis 跳过，0 失败/错误）、137 个测试类；前端 guard/build/budget 通过。 |

## 第三方组件与外部依赖

本仓库**只包含自研代码**；下列内容均为第三方，随项目一起运行但不属于本项目开发成果。
许可证信息以各项目官方仓库为准（这里标注版本与用途便于溯源）。

### 一、外部服务/程序（需单独安装运行）

| 组件 | 版本 | 用途 | 许可证 |
|------|------|------|--------|
| [AstrBot](https://github.com/AstrBotDevs/AstrBot) | 4.28.1 | AI 对话 / 摘要 / 分析的 Agent 引擎，本项目通过其 OpenAPI（`/api/v1/chat`、`/api/v1/file`、配置档案）调用 | AGPL-3.0 |
| [NapCatQQ](https://github.com/NapNeko/NapCatQQ) | 4.x | QQ 协议端（OneBot 11）：收发消息、拉群成员/群列表、上传群文件 | 自定义许可（见其仓库 LICENSE） |
| [GPT-SoVITS](https://github.com/RVC-Boss/GPT-SoVITS) | v5（分支 cuda_graph_accel_v5） | TTS 语音合成（把 AI 回复念出来）。运行时已从 v2Pro 迁移到 v5；v5 能按 checkpoint 自动识别架构，现有 v2Pro 架构权重可直接加载，训练侧走 v5 LoRA | MIT |
| [MySQL](https://www.mysql.com/) | 9.5（本机实测；8.x 亦可） | 业务数据库 `qq_chat` | GPLv2 / 商业双许可 |
| [RabbitMQ](https://www.rabbitmq.com/) | 4.2（本机实测；CI/compose 用 3.12 镜像） | 消息队列（媒体下载 / 语音转码 / AI 分析 / 群日报） | MPL-2.0 |
| [MinIO](https://min.io/) | 最新版 | 可选的对象存储（本机未启动时自动回退本地磁盘存储） | AGPL-3.0 |

> 这些组件都**不在本仓库内**：部署时按 `doc/` 手册单独安装，`.env` 里填地址与令牌即可。

### 二、后端依赖（Maven，`backend/pom.xml`）

| 依赖 | 版本 | 用途 | 许可证 |
|------|------|------|--------|
| Spring Boot（web / validation / websocket / data-jpa / amqp / security / test） | 3.2.0 | Web、参数校验、WebSocket 推送、JPA、RabbitMQ、鉴权、测试 | Apache-2.0 |
| **Groovy** | 3.0.22 | **Groovy 脚本插件引擎**：`GroovyClassLoader` 加载 `backend/plugins/*.groovy`（详见下节） | Apache-2.0 |
| Apache HttpClient5 | 5.3 | 调 AstrBot / NapCat / GPT-SoVITS 的 HTTP 客户端 | Apache-2.0 |
| JJWT（api / impl / jackson） | 0.12.3 | JWT 签发与校验 | Apache-2.0 |
| sqlite-jdbc | 3.45.2.0 | 只读/维护 AstrBot 的 `data_v4.db`（读人格列表、写无工具副本） | Apache-2.0 |
| Caffeine | 随 Boot 版本 | 本地缓存（JWT 黑名单等） | Apache-2.0 |
| Flyway（core / mysql） | 随 Boot 版本 | 数据库版本管理（当前 `FLYWAY_ENABLED=false`） | Apache-2.0 |
| spring-boot-starter-actuator | 随 Boot 版本 | 健康检查与指标端点（`/actuator/health`、`/actuator/prometheus`） | Apache-2.0 |
| micrometer-registry-prometheus | 随 Boot 版本 | 业务指标（`qqai.*`）与 JVM/HTTP 指标的 Prometheus 暴露 | Apache-2.0 |
| MySQL Connector/J | 随 Boot 版本 | MySQL 驱动 | GPLv2 + FOSS 例外 |
| H2 | 随 Boot 版本 | 单元测试内存库 | MPL-2.0 / EPL-1.0 |
| MinIO Java SDK | 8.5.7 | 对象存储客户端 | Apache-2.0 |
| Thumbnailator | 0.4.20 | 图片缩放/缩略图 | MIT |
| Apache Commons Exec | 1.3 | 调外部进程（PowerShell / cmd，组件启停） | Apache-2.0 |
| Jackson JSR-310 | 随 Boot 版本 | `LocalDateTime` 序列化 | Apache-2.0 |
| spring-dotenv | 3.0.0 | 读取 `backend/.env` | MIT |

### 三、前端依赖（npm，`frontend/package.json`）

| 依赖 | 版本 | 用途 | 许可证 |
|------|------|------|--------|
| Vue | 3.5.30 | 前端框架 | MIT |
| vue-router | 4.6.4 | 路由 | MIT |
| **markdown-it** | 14.1.0 | **Markdown 渲染**（AI 回复 / 摘要 / 站内文档的 Markdown → HTML） | MIT |
| **DOMPurify** | 3.1.6 | 渲染前对 HTML 做 XSS 清洗（与 markdown-it 配套） | Apache-2.0 / MPL-2.0 |
| ECharts | 6.1.0 | 管理后台图表 | Apache-2.0 |
| vue-echarts | 8.0.1 | ECharts 的 Vue 封装 | MIT |
| Vite | 8.2.1 | 构建/开发服务器（含 rolldown 打包器） | MIT |
| @vitejs/plugin-vue | 6.0.5 | Vite 的 Vue 单文件组件支持 | MIT |
| playwright-core | 1.61.1 | 仅开发期使用：端到端回归脚本 `frontend/scripts/*.mjs` | Apache-2.0 |

> 图标：`frontend/src/components/Icon.vue` 里的 SVG 路径取自 **Material Design Icons**（Apache-2.0），
> 按项目需要做了增删与颜色适配，未引入图标字体或图标库依赖。

### 四、后端 Groovy 插件（`backend/plugins/*.groovy`）

插件**引擎**是第三方（Groovy 3.0.22，见上表）；放在 `backend/plugins/` 下的 4 个脚本是本项目自研，
用于对 AI 回复做后处理，随 jar 一起分发：

| 脚本 | 作用 |
|------|------|
| `MarkdownCleanerPlugin.groovy` | 兜底清理工具 JSON 残留与多余空行 |
| `SummaryCardPlugin.groovy` | 把「摘要：xxx」这类行转成可折叠的 `<details>` 块 |
| `TocMarkerPlugin.groovy` | 文本含 Markdown 标题时在开头插入 `[TOC]`，供前端生成目录 |
| `AutoLinkPlugin.groovy` | 把文本里的裸 URL 转成 Markdown 链接 |

> 接口约定见 `backend/src/main/java/com/qqai/plugin/AiResponsePlugin.java`：实现该接口（`name()` / `order()` / 处理方法）
> 并放进 `backend/plugins/`，即由 `PluginManager` 用 `GroovyClassLoader` 加载执行。

### 五、AstrBot 侧第三方插件（部署环境，不在本仓库）

本项目调用的是 AstrBot 的**模型与人格**能力，不依赖具体插件；但当前部署环境另外装了下列
第三方 AstrBot 插件（可用于扩展 QQ 侧行为，属于别人的作品）：

`astrbot_plugin_angel_smile`、`astrbot_plugin_bilivideo`、`astrbot_plugin_cet6`、
`astrbot_plugin_gpt_sovits`、`astrbot_plugin_img_tool`、`astrbot_plugin_knowledge_base`、
`astrbot_plugin_opencode`、`astrbot_plugin_pixiv_reborn`、`astrbot_plugin_screen_companion`、
`astrbot_plugin_self_evolution`、`astrbot_plugin_skland`

### 六、内容与素材来源（非代码）

| 内容 | 位置 | 来源与归属 |
|------|------|------------|
| 人格提示词（`doc/personas/*.md`） | 仓库内 | 由本项目按《人格编写规范》重写整理；**角色形象与设定版权归原作者** —— 「瑞吉儿·加德纳」出自《杀戮的天使》，「爱莉希雅」出自《崩坏3》（© miHoYo），「灰泽满」为 VirtuaReal 所属虚拟主播。仅供个人学习使用，请勿商用 |
| 「无工具人格副本」与配置档案 | AstrBot 数据库（运行时生成） | 由本项目脚本/服务按用户所选人格克隆生成，原始人格不受影响 |
| QQ 头像、群名、群成员昵称 | 运行时经 NapCat 获取 | 归腾讯/群成员所有，仅本地展示，不入库到本仓库 |
| 音色训练素材（语音 + 转写文本） | 本地，不入库 | 「尤斯蒂娅」取自《秽翼的尤斯蒂娅》（游戏语音解包）；「籠女」取自《废村少女 ～妖异魅惑的笼之乡》（游戏语音解包）；「灰泽满」取自其 B 站直播回放（公开视频音频）。**角色声音权利归原配音演员/发行方所有**，本项目仅本地训练自用，不随仓库分发模型权重，请勿商用或公开传播 |
| 站内文档与用户手册 | `doc/`、`frontend/src/docs/` | 本项目自研 |

> 若你二次分发本项目，请一并遵守上表中各第三方组件的许可证（尤其是 **AstrBot 的 AGPL-3.0**：
> 若你修改并向网络用户提供 AstrBot 本身，需按 AGPL 开放相应源码）。

## 许可证

本项目仅供本人学习和毕业设计使用。
