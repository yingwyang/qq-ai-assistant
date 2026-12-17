---
title: 部署与运维
description: 环境要求、环境变量、启动顺序、反向代理、日志备份与安全清单
updated: 2026-12-17
---

## 环境要求

本项目默认在 Windows 10/11 与 PowerShell 7 上开发，组件编排的描述符含 `cmd.exe`、Explorer 与 Windows 路径。后端与前端主体是跨平台的，其他系统需按实际环境改写启动命令并自行托管外部组件。

| 项目 | 要求或说明 |
| --- | --- |
| JDK | 开发、构建与运行使用 JDK 21。`backend/pom.xml` 设置 `<java.version>17</java.version>`，编译目标为 17；父项目 Spring Boot 3.2.0。 |
| Maven | 3.8 或更高。 |
| Node.js 与 npm | 当前前端依赖 Vite 8，`engines.node` 为 `^20.19.0 || >=22.12.0`，使用满足该范围的 Node 与匹配的 npm。项目没有 `npm test` 脚本，构建、守卫和预览用下文给出的实际脚本。 |
| MySQL | 8.0，库名默认 `qq_chat`，字符集 utf8mb4。 |
| RabbitMQ | 3.12 或兼容版本，启用管理插件便于查队列。后端默认必需；不要把它当作只影响后台任务的可选中间件。 |
| Redis | 可选共享层。默认启用，使用 127.0.0.1:6379；未启动或故障时代码回退，仅需单实例能力时可设 `REDIS_ENABLED=false`。 |
| MinIO | 可选。上传接口依赖它，群聊媒体下载与普通聊天不需要服务在线；但启动校验要求 `MINIO_ACCESS_KEY`、`MINIO_SECRET_KEY` 非空，未部署 MinIO 时填写占位值并通过配置关闭不需要的上传入口或接受上传报错。 |
| Python 与模型 | 本地 Embedding sidecar 需要 Python 环境、FastAPI、sentence-transformers 与模型文件。GPT-SoVITS 与语音转码另需各自 Python/FFmpeg 等运行依赖，按其目录说明配置。 |
| 浏览器 | 支持现代 ES 模块、WebSocket 与 Cookie 的当前主流浏览器。 |

## 配置与环境变量

后端从进程环境与 `application.yml` 读取配置，`spring-dotenv` 还会加载工作目录下的 `.env`。仓库提供 `.env.example` 作为变量清单，README 的复制命令为：

```powershell
# 在仓库根执行，把模板放到后端工作目录
Copy-Item .env.example backend\.env
# Docker Compose 读取项目根 .env，不使用后端目录里的那份
Copy-Item .env.example .env
```

`.env.example` 是模板，注释里可能保留旧说明。不要原样复制示例密码或注释到生产，实际采用的键与默认值以 `backend/src/main/resources/application.yml` 和本文为准。`.env` 不提交仓库。

### 启动校验必需项

`SecurityPropertiesValidator` 在启动时检查以下值，缺失或不合规会抛异常终止启动：

- `JWT_SECRET`：非空且长度至少 32 个字符。用密码管理器或 `RandomNumberGenerator` 生成高熵随机串，不复用示例值。
- `NAPCAT_TOKEN` 与 `NAPCAT_WEBHOOK_TOKEN`：OneBot 调用令牌与入站 Webhook 校验令牌，均非空。即使当前用官方渠道，这两个属性也要有值才能通过校验，填随机占位串并妥善保管即可；启用 OneBot 渠道时必须与 NapCat 或 SnowLuma 的配置一致。
- `MINIO_ACCESS_KEY` 与 `MINIO_SECRET_KEY`：非空。不用 MinIO 时填非空占位值，不能留空依赖默认空串启动。
- 数据库连接在启动时由连接池建立，凭据错误会导致启动失败；RabbitMQ 在声明运行器处连接，默认同样是硬依赖。AstrBot、GPT-SoVITS 的令牌不在上述校验器里，缺失通常表现为对应功能不可用。

### 数据库与中间件

- `DB_URL` 默认连接本机 `3306/qq_chat`，含 `serverTimezone=Asia/Shanghai`；`DB_USERNAME` 默认 `root`，`DB_PASSWORD` 默认空。生产必须显式配置密码，按最小权限创建应用账号更好。
- `RABBITMQ_HOST`、`RABBITMQ_PORT`、`RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD`、`RABBITMQ_VHOST` 对应 Spring Rabbit 属性。模板与 compose 常用 `RABBITMQ_PASSWORD` 设置密码。默认账号游客 `guest` 只应在本机使用。
- `REDIS_ENABLED` 默认 `true`；`REDIS_HOST=127.0.0.1`、`REDIS_PORT=6379`、`REDIS_PASSWORD` 可配，连接超时 2 秒。远程 Redis 应设 `requirepass` 并配置密码。
- `MINIO_ENDPOINT` 默认 `http://127.0.0.1:9000`，存储桶 `qq-chat-files`，`MINIO_ACCESS_KEY`、`MINIO_SECRET_KEY` 为访问凭据。启用上传时要真实可连且桶可被创建或已存在。
- `SERVER_PORT` 默认 `8081`；`JPA_DDL_AUTO` 默认 `none`；`FLYWAY_ENABLED` 默认 `true`。

### 应用、注册与邮件

- `ADMIN_INIT_PASSWORD`：可选。仅在没有用户名为 `admin` 的账号且首次初始化时生效；设置值非空且长度至少 8 才采用，否则生成 16 位随机密码。
- `APP_COOKIE_SECURE` 默认 `false`，生产 HTTPS 设 `true`；`CORS_ALLOWED_ORIGINS` 与 `TRUSTED_PROXIES` 控制跨域与可信代理，默认只适合本机开发。代理环境下按真实入口配置可信代理，不把任意来源加入信任。
- `APP_REGISTRATION_ENABLED` 默认 `true`；`REGISTRATION_REQUIRE_INVITE` 默认 `false`。开放注册但不想陌生人自助建号时，关闭注册或启用邀请码门禁，然后在后台创建邀请码发给需要的人。
- `MAIL_ENABLED` 默认 `false`。开启邮件找回需设 `true`，并配置 `MAIL_HOST`、`MAIL_PORT`（默认 465）、`MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_FROM`、`MAIL_SSL_ENABLED`；`MAIL_FRONTEND_URL` 用于邮件内前端地址，`MAIL_CODE_TTL_MINUTES` 默认 10。`MAIL_PASSWORD` 用邮箱服务商授权码，不写个人登录密码。邮件服务未配置时找回请求仍对外成功但不送达，属于防枚举设计。
- `OPS_ALERT_WEBHOOK` 可选，供运维脚本或巡检在失败时推送告警；它不会让应用自动恢复。
- AI 成本风控（2026-12-17 第二阶段）：`CREDITS_RISK_GUARD_ENABLED` 默认 `true`，关闭后仍记账和上报指标但不拦截；`CREDITS_RISK_DAILY_ABSORBED_LIMIT` 默认 `1000`、`CREDITS_RISK_USER_DAILY_ABSORBED_LIMIT` 默认 `200`（积分口径，小于等于 0 关闭对应阈值）。只拦截新的付费调用，赠送/管理员免费不受限，按服务器本地自然日重置。预授权租期 `CREDITS_RESERVATION_TTL_MINUTES` 默认 15、回收周期 `CREDITS_RESERVATION_REAP_INTERVAL_MS` 默认 30000，聊天冻结目标倍数 `CREDITS_RESERVATION_CHAT_MULTIPLIER` 默认 4.0。修改这些环境变量并重启后端后生效，后台只读展示，不提供在线关闭开关。多实例共享同一数据库时，按日统计和行锁均以数据库为准，无需额外共享内存。

### AI、官方渠道与组件路径

- AI 对话、摘要与日报依赖 AstrBot 的模型网关。`ASTRBOT_API_URL`、`ASTRBOT_TOKEN`、`ASTRBOT_HOME` 等在后端配置与后台模型来源页管理。`ai.summary.*` 与 `ai.reply.*` 有运行时覆盖，后台保存后写入覆盖文件，无需重启；`ai.fallback` 的 OpenAI 兼容兜底默认关闭。
- 官方机器人默认只启用一个生效配置，由用户在用户中心填 AppID、AppSecret 并激活，管理员在 IM 配置页选择 `official` 后重启。相关平台侧 IP 白名单、事件订阅与群内“接收所有消息”设置要在开放平台完成。官方消息窗口、频控与发送限制见架构文档；当前出站与窗口验证只有单测、HTTP mock 与只读夹具，不宣称真实官方群联调完成。
- `NAPCAT_HOME` 默认 `../../napcat/NapCat.Shell`，相对 `backend/`；`NAPCAT_WEBUI_URL` 默认 `http://127.0.0.1:6099/webui`。
- `SNOWLUMA_HOME` 默认示例为 `D:/SnowLuma-v2.2.1-win-x64`，应改成自己的发行版目录并避免放在低完整性权限目录；`SNOWLUMA_AUTO_START` 默认 `true`；`SNOWLUMA_WEBUI_URL` 默认 `http://127.0.0.1:5099`。未配置 `im.snowluma.vnc-url` 时登录入口落到本机 WebUI 进程注入，配置了才走 noVNC。
- `ASTRBOT_HOME` 默认 `../../Astrbot`；`GPT_SOVITS_INSTALL_DIR`、`GPT_SOVITS_INFER_CONFIG` 与 `GPT_SOVITS_*` 指向实际解释器、安装目录和推理配置；TTS 端点池与角色由后台语音配置或环境变量管理。
- Embedding：后端 `KB_EMBEDDING_BASE_URL` 默认 `http://127.0.0.1:8099/v1`，`KB_EMBEDDING_MODEL` 默认 `BAAI/bge-small-zh-v1.5`，`KB_EMBEDDING_DIM=512`；组件工作目录 `EMBEDDING_HOME` 默认 `../embedding`，解释器 `EMBEDDING_PYTHON` 默认 `python`，`EMBEDDING_AUTO_START` 默认 `true`。模型文件不随仓库分发，首次使用按 `embedding/README.md` 运行 `embedding/download-model.ps1` 下载到 `embedding/models/bge-small-zh-v1.5`，安装 `embedding/requirements.txt`。`/health` 的 `not_loaded` 是模型尚未懒加载，不等同于 sidecar 进程不可用。
- RAG 邻域背景（需重启，默认开启）：`KB_NEIGHBOR_EXPANSION_ENABLED=true`，`KB_NEIGHBOR_BEFORE=2`、`KB_NEIGHBOR_AFTER=2`，单条邻域最多 `KB_NEIGHBOR_MAX_CHARS=120` 字，每个锚点邻域合计最多 `KB_NEIGHBOR_TOTAL_CHARS=240` 字（省略号计入预算，按离锚点由近到远分配）。只取同群未删除/未撤回/未归档且有发送时间的有效消息；某锚点查询失败仅保留原锚点，不阻断检索。邻域只用于生成上下文，召回评测仍按原 Top-K 锚点 ID 计分；当前真实 100 题复测锚点 93/100、邻域未救回额外 gold，不宣称提升召回。

## 启动顺序与本机运行

### 1. 准备数据库与中间件

用 Docker Compose 启动 MySQL 与 RabbitMQ 时，先在项目根 `.env` 填好 compose 需要的 `DB_PASSWORD` 与 `RABBITMQ_PASSWORD`，密码不要含导致 compose 解析异常的未转义字符。compose 中的 MySQL 8.0 与 RabbitMQ 3.12 管理镜像默认把 `3306`、`5672`、`15672` 绑定到 `127.0.0.1`，这是开发配置，不是用于公网暴露的编排。

```powershell
docker compose up -d
docker compose ps
docker compose logs --tail 50 mysql
```

没有用 compose 时，自行安装 MySQL 8 并创建 `qq_chat` 空库，确保 utf8mb4 字符集；再安装并启动 RabbitMQ，为应用创建专用用户、虚拟主机与权限，不要给公网开放 `guest`。Redis 与 MinIO 按需启动，不需要时保持关闭并设 `REDIS_ENABLED=false` 即可；MinIO 凭据仍给占位值通过校验。

### 2. 初始化数据库结构

当前 `application.yml` 默认 `spring.flyway.enabled=true`、`ddl-auto=none`、`baseline-on-migrate=true`、`baseline-version=1`。迁移文件位于 `backend/src/main/resources/db/migration`，基线 `V1__baseline.sql` 之后有 `V2__add_ai_reply_turns.sql`、`V3__add_invite_codes.sql`、`V4__password_reset_codes.sql`、`V5__credit_reservation.sql`（冻结余额与预授权账本）及 `V6__credit_risk_indexes.sql`（报价影子成本列、日汇总及用户日汇总索引）。V5/V6 是增量账本结构；升级前先备份，启动查看 Flyway 日志，勿编辑已应用迁移的校验内容。

空库首次启动由 Flyway 应用迁移并建立业务表、向量表与版本表。已有数据库若历史表已存在，基线策略会跳过 V1 再应用后续版本，不应手动重复导入 V1。`backend/src/main/resources/init-mysql.sql` 是早期手工参考脚本，不是现行部署入口，不要与 Flyway 混用。升级前先备份数据库；启动后查看日志中的迁移结果，异常时不要直接把 `JPA_DDL_AUTO` 改成 `update` 掩盖版本问题。详细迁移说明见 `doc/DB-MIGRATIONS.md`。

### 3. 启动后端

固定工作目录为 `backend/`。`application.yml` 中若干相对路径、插件加载器与数据目录都以进程工作目录为基准，从仓库根直接 `java -jar backend/target/...` 会改变 `plugins`、`data`、`logs` 等位置。

```powershell
cd backend
mvn -B -ntp spring-boot:run
```

开发时也可先构建再运行：

```powershell
cd backend
mvn clean package -DskipTests
java -jar target/qq-ai-assistant-1.0-SNAPSHOT.jar
```

需要跑后端测试时用 `mvn -B -ntp test`，测试配置会关闭 Redis、本地组件监听等外部依赖，不要把测试属性当作生产建议。启动过程中若 RabbitMQ 不可达会直接失败，先确保中间件在线再查其他配置。后端控制台和文件日志会记录启动端口、Flyway 迁移、RabbitMQ 声明结果与组件检查日志。

### 4. 启动前端

开发模式在另一个终端从 `frontend/` 运行，Vite 默认监听 `5173`，把 `/api`、`/images`、`/uploads` 代理到 `http://localhost:8081`，把 `/ws` 代理到 WebSocket。后端端口不是 `8081` 时同步调整代理配置。

```powershell
cd frontend
npm install
npm run dev
```

质量检查与构建用实际存在的脚本：

```powershell
npm run guard
npm run build
npm run preview
```

`guard` 运行前端守卫与文案检查，不是单元测试。构建产物在 `frontend/dist`，用于静态服务器或带 API 反向代理的同源部署。`package.json` 还有预算与端到端脚本，按脚本定义执行，不能假设有 `npm test`。

### 5. 首次管理员登录

`config/DataInitializer.java` 只在 `findByUsername("admin")` 不存在时初始化管理员，已有任意用户名为 `admin` 的账号时跳过。初始化规则：

- 未设置 `ADMIN_INIT_PASSWORD`，或它的值为空、长度不足 8：生成 16 位随机密码。密码不输出到日志，日志只提示密码文件的绝对路径；随机密码写入相对工作目录的 `data/initial-admin-password.txt`，从 `backend/` 启动对应 `backend/data/initial-admin-password.txt`。文件内说明初始密码事项，需在首次登录后立即改密并删除该文件。
- 设置了非空且长度至少 8 的 `ADMIN_INIT_PASSWORD`：采用该值，只提示来源为环境变量，不写入上述密码文件。使用它意味着密码可能留在环境文件或部署配置中，登录改密后同时移除这个变量并重启，避免长期保留初始凭据。
- 首次登录没有强制改密校验，改密与删除文件必须由管理员主动完成。文件写入失败时日志提示改用环境变量重启。已有管理员忘记密码时用另一位管理员重置或按脚本维护流程处理，不要直接改库传明文。

首次使用 NapCat 渠道时，在管理后台组件控制启动 `napcat`，QQ 扫码登录，并把 OneBot 上报与调用配置指向后端 `8081`。官方渠道在用户中心填机器人配置并激活、管理员启用当前机器人、选择 `official`、重启后端；它不经过 NapCat 二维码接口。SnowLuma 与 NapCat 互斥，切换渠道保存后需重启后端，组件状态页会根据渠道显示是否可自动拉起。

## 登录后的组件启动

登录接口与 `/api/auth/me` 会异步触发 `PluginEnsureService`，延迟后调用编排器按顺序检查自动启动项。NapCat 仅当前渠道为 NapCat 时启用；SnowLuma 仅当前渠道为 SnowLuma 时自动启动；AstrBot、GPT-SoVITS、Embedding 默认参与自动启动。Embedding 可在 `EMBEDDING_AUTO_START=false` 时只手动启动，而不是默认关闭。自动启动只针对满足 `enabled !== false && autoStart !== false` 的组件，且依赖命令和目录有效。

管理员打开后台组件控制可查看五个组件：NapCat、SnowLuma、AstrBot、GPT-SoVITS、Embedding（RAG）。启动、停止、重启走统一接口并写审计。就绪探针只证明进程或端口、HTTP 可达：NapCat 进程在不代表 QQ 已登录，Embedding 进程在也不代表模型已加载。运行中连续探活失败会显示 `DEGRADED`，编排器不自动重启；失败后查看 `lastError` 与组件日志再重试。README 提到的 `qqai-launcher` 与看门狗不随仓库分发，不应把“自动恢复进程”写成开箱即用能力。

## 端口清单

| 端口 | 服务 | 默认与说明 |
| --- | --- | --- |
| `8081` | 后端 HTTP 与 WebSocket | `SERVER_PORT` 可改；OneBot 调用与反向代理指向它。 |
| `5173` | Vite 开发服务器 | 生产由静态站点或反向代理替代。 |
| `3306` | MySQL | 默认本机；生产限制来源并设强密码。 |
| `5672`、`15672` | RabbitMQ AMQP、管理界面 | 后端必需 AMQP；管理界面仅管理员本机访问。 |
| `6379` | Redis | 可选共享层；远程要求口令与访问控制。 |
| `9000`、`9001` | MinIO API、Console | 可选，开启上传时再提供。 |
| `6099`、`6100` | NapCat WebUI、OneBot HTTP | 仅 NapCat 渠道使用，`6100` 是默认 OneBot API。 |
| `3000`、`3001`、`5099` | SnowLuma OneBot、附加服务、WebUI | 仅 SnowLuma 渠道；探针检查 `5099`，与 NapCat 渠道互斥部署。显式配置 `im.snowluma.vnc-url` 时 noVNC 可能是部署自定的其他地址。 |
| `6185` | AstrBot | AI 网关，默认 TCP 探活。 |
| `8000` | GPT-SoVITS 推理 | TTS 服务；组件描述符中的 WebUI 地址另指向 `9874`，以实际部署为准。 |
| `8099` | 本地 Embedding sidecar | 只监听回环；`/health` 与 OpenAI 兼容 `/v1/embeddings`。 |
| 进程内 | QQ 官方机器人网关 | 后端内 WebSocket，不新增对外监听端口；入站由网关主动连接，出站调开放平台。 |

## 生产部署与反向代理

构建前端后把 `frontend/dist` 交给同源的静态服务器。后端可继续由 JDK 21 直接运行 jar，也可按团队规范托管为服务，但工作目录要指向 `backend/`。反向代理至少处理四类路径：`/api` 转后端 HTTP，`/images` 与 `/uploads` 转后端 HTTP，`/ws/messages` 转后端 WebSocket 并带 `Upgrade`、`Connection` 头。Vite 自身的 `/ws` 代理只是开发兜底，浏览器业务下行端点为 `/ws/messages`。大文件上传的请求体上限要与后端匹配，超时不能小于日报同步生成或大模型调用所需时间。

推荐使用 HTTPS 同源部署。把 `APP_COOKIE_SECURE=true` 后浏览器只在 HTTPS 发送 `qqai_token`；反向代理正确传递原始协议与客户端地址，`TRUSTED_PROXIES` 只列自己的代理。若前后端确需跨域，设置明确的 `CORS_ALLOWED_ORIGINS` 并处理凭据 Cookie 的 SameSite 限制，开发默认的 localhost 来源不能直接用于公网。

## 日志与健康检查

后端 logback 使用相对工作目录 `./logs`，从 `backend/` 启动时文件在 `backend/logs/application.log`。日志按天与大小滚动，单文件上限 20MB，保留 14 天，总大小上限 500MB；控制台格式包含时间、线程、级别、traceId 与 logger，文件内容相同。组件受管日志位于 `backend/logs/components/<id>.log`，例如 `embedding.log`；具体进程的输出也看控制台、`lastError` 与对应安装目录日志。前端开发日志在 Vite 终端与浏览器控制台。业务审计单独存数据库，由管理员在日志页查看，不与应用日志混在一起。

轻量检查与需要认证的依赖检查要分开：

```powershell
# 公开存活检查，只说明后端响应与网关检查结果，不证明数据库或 RabbitMQ 全健康
Invoke-RestMethod http://127.0.0.1:8081/api/system/health

# 管理员会话：登录后 Cookie 存在 WebSession，后续请求自动携带
$session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$body = @{ username = 'admin'; password = '<ADMIN_PASSWORD>' } | ConvertTo-Json
Invoke-RestMethod -Uri http://127.0.0.1:8081/api/auth/login -Method Post -ContentType 'application/json' -Body $body -WebSession $session
Invoke-RestMethod -Uri http://127.0.0.1:8081/api/system/components -WebSession $session
Invoke-RestMethod -Uri http://127.0.0.1:8081/actuator/health -WebSession $session
```

`/actuator/health` 仅 ADMIN 可读，可看数据库、RabbitMQ 等聚合状态；Redis 健康指示器关闭，Redis 离线不会让总体 DOWN。Prometheus 指标在 `/actuator/prometheus`，允许本机回环地址或管理员读取。`/api/system/component-status` 是公开兼容端点，给登录页状态灯使用，返回五个组件的运行态摘要，不是详细依赖诊断。仓库 `backend/scripts/healthcheck.ps1` 与 `run-healthcheck.ps1` 可供巡检参考，脚本参数和任务注册需按当前 Windows 环境核对。旧文档引用的 `db-backup.ps1` 不在当前 `backend/scripts` 清单中，定时备份不能假定开箱即用；`install-scheduled-tasks.ps1` 也可能依赖外部脚本或 `qqai-launcher`，执行前先阅读内容并确认依赖存在。看门狗任务与 `qqai-launcher/` 不入库，不能当作仓库保证。

## 备份与恢复

需要一起保护的对象分四类：

1. **MySQL 业务库**：用户、群配置、消息、向量、订单、积分、审计与 `flyway_schema_history`。后台管理接口 `POST /api/admin/backup` 会在后端 `data/backups` 生成逻辑 SQL 备份，可在页面下载。生产也可用 `mysqldump` 的一致性快照（`--single-transaction` 对 InnoDB 生效）输出到独立磁盘；停写或停后端可得到更简单的恢复窗口。备份成功后按可用磁盘与变更频率设置保留份数，并定期在临时库实际恢复验证。
2. **`backend/uploads/`**：群图片、视频、语音、文件、头像与 TTS 产物；数据库只存记录或相对路径，不存二进制。仓库有 `backend/scripts/backup-media.ps1` 把 `backend/uploads` 与 `backend/data` 镜像到 `backups/media`、`backups/data`。它使用 robocopy 镜像，源端删除会传播到备份副本，不保留历史版本，重要环境应另做版本化或异地副本。
3. **`backend/data/` 与 `.env`**：包括运行时覆盖配置 `application-override.properties`、API 密钥、上传或模型所需凭据与可选 Redis 快照。这些可能包含敏感值，备份要加密、限制权限，不与公开构建产物放一起。`backups/data` 不自动等于只含可公开内容。
4. **可选存储**：若启用 MinIO 文件上传记录，单独备份对应桶与数据库记录；Redis 可用 `backup-redis.ps1` 或服务端快照备份运行态键，但 Redis 大部分是限流、黑名单、序号和短时缓存，不是主要业务事实来源。Redis 丢数据后黑名单会在应用启动或每小时同步时由数据库恢复，计数会重置。

恢复步骤：

1. 停后端和会产生后台写入的组件，先保留故障现场，把当前库与上传目录另存一份。
2. 重建与 `DB_URL` 一致的空库，用 UTF-8 客户端字符集导入选定 SQL。保留 `flyway_schema_history`；若备份来自启用 Flyway 前旧版本，首次启动按基线策略处理，代码版本较新时让 Flyway 应用缺失迁移。
3. 把同一时间批次的 `uploads`、`data` 覆盖回 `backend/`，核对 `.env`、`JAR`/前端版本与外部 Embedding 模型一致。恢复数据库但不恢复媒体会出现有记录无文件；反向只恢复媒体而数据库回滚到更早时点会产生孤立文件或不一致元数据。
4. 启动后端，看 Flyway 与 RabbitMQ 日志，验证管理员登录、消息读取、组件状态与一条新消息链路。Redis 可作为缓存先不启动，恢复后观察限流计数与黑名单；需要完整跨实例语义时核验 Redis 与数据库同步。

## 安全清单

- `.env`、运行时覆盖配置、数据库与媒体备份只存受控机器，权限最小化，不提交仓库、不贴公开聊天。聊天与邮件含个人数据，异地副本和备份应加密。
- 设置高熵 `JWT_SECRET`、强数据库与 RabbitMQ 密码，替换所有模板占位值与默认 `guest`。轮换 JWT 密钥会让全部已签发令牌失效，先规划重新登录。不要用环境变量长期保留初始管理员密码，首次登录立即改密并删除 `data/initial-admin-password.txt`。
- HTTPS 下设置 `APP_COOKIE_SECURE=true`，只允许可信来源 CORS 与可信代理，不把管理接口直接裸露公网。组件日志、二维码、OneBot 与官方凭据不得显示在公开页面或提交记录。
- MySQL、RabbitMQ 管理界面、Redis、MinIO、Embedding `8099`、NapCat/SnowLuma WebUI 与 GPT-SoVITS 只监听回环或受信内网；Redis 远程访问加口令与防火墙，MinIO 使用真实独立密钥，不使用开发默认值。官方机器人 AppSecret 用加密保存且不截图外传，开放平台出口 IP 白名单按实际出口填写。
- 控制谁能注册：关闭不需要的注册或开启邀请码门禁并周期停用泄露邀请码；给管理员最小人数，保护最后一位可用管理员，离岗人员先停用并重置密码。
- 生产保持 Flyway 管理结构，不通过 `ddl-auto=update` 自动改表；升级前备份，迁移脚本评审后再执行。仅本机或可信回环访问 Actuator 指标，Prometheus 端点不直接暴露公网。
- 官方机器人群出站、图片与文件、TTS 和窗口策略的文档口径是“代码已接入并受本地预检”，不要据此省略开放平台真实联调、出口白名单与配额验收。NapCat 重启会断 QQ 登录，换号由管理员确认，避免多个机器人实例同时抢登同一账号。
