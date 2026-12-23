---
title: 系统配置
description: 自建部署的组件端口、环境变量、启动顺序与状态检查
updated: 2026-12-17
---

本页面向部署者和管理员。开始前请确认谁能访问前端、后端使用哪个数据库，以及通过哪个渠道接入 QQ。密钥只写入本机环境文件，不要粘贴到文档、群聊或公开仓库。

## 组件与端口

下表是默认地址和端口，实际值以部署配置为准。接入 QQ 时，从三种渠道中选一种作为当前渠道。

| 组件 | 默认端口 | 作用 | 可用性说明 |
|------|----------|------|------------|
| MySQL | 3306 | 用户、群消息、积分、订单等业务数据 | 后端必需 |
| RabbitMQ | 5672，管理界面 15672 | 媒体处理、摘要、广播等异步任务 | 后端必需，连接失败会导致启动失败 |
| 后端 API | 8081 | 业务接口、WebSocket、OneBot 回调 | 必需 |
| 前端页面 | 开发服务器 5173 | 用户界面与管理后台 | 必需 |
| Redis | 6379 | 共享限流计数与登录失效记录等 | 可选；不可用时回退到进程内或数据库 |
| MinIO | 9000，控制台通常为 9001 | 可选对象存储 | 媒体可走本地存储；当前启动校验仍要求访问密钥非空 |
| NapCat | WebUI 6099，OneBot 6100 | 当前渠道为 NapCat 时登录机器人 QQ、收发事件 | 按渠道选择 |
| SnowLuma | 3000、3001、5099 | 当前渠道为 SnowLuma 时提供 OneBot 接入，5099 为 WebUI 默认地址 | 按渠道选择 |
| QQ 官方机器人 | 无本地固定端口 | 通过 QQ 开放平台凭据建立官方消息网关 | 按渠道选择 |
| AstrBot | 6185 | AI 对话、摘要、人格及模型调用 | HTML 页面与 AI 功能需要；不启用时无 AI 生成能力 |
| GPT-SoVITS | 8000 | 语音合成 | 可选，按需启用 |
| Embedding（RAG 向量服务） | 8099 | 为群知识库生成与查询向量 | 可选；不可用时 RAG 降级为关键词检索 |

MySQL、RabbitMQ、后端与前端构成基础运行环境。AstrBot、GPT-SoVITS 与 Embedding 提供额外能力，是否运行以组件页状态和实际配置为准。

## 配置文件放在哪里

仓库根目录的 `.env.example` 是环境变量模板。后端在 `backend` 目录启动，本机部署可把模板复制为后端目录下的 `.env`：

```powershell
Copy-Item .env.example backend\.env
```

然后编辑 `backend/.env`。项目使用 `spring-dotenv` 读取环境变量，也可以由操作系统、容器编排或进程管理器注入同名变量。不要把真实 `.env` 提交到版本库。

使用仓库的 `docker-compose.yml` 时，变量替换由根目录的 `.env` 驱动，和 `backend/.env` 是两份用途不同的文件。选择容器运行基础服务时，按 compose 中的变量名准备根目录配置。

### 启动时会检查什么

当前启动校验要求以下值非空：

- `JWT_SECRET` 至少 32 个字符。
- `NAPCAT_TOKEN` 与 `NAPCAT_WEBHOOK_TOKEN` 非空。
- `MINIO_ACCESS_KEY` 与 `MINIO_SECRET_KEY` 非空。即使暂时只使用本地媒体存储，也需保留非空值才能通过校验。
- MySQL 与 RabbitMQ 连接参数要能连通实际服务，否则后端在启动阶段报错。

数据库密码、RabbitMQ 密码、AstrBot 与 GPT-SoVITS 的 Token 不由这项强校验兜底。配置后要逐项验证连接。模板中的注释可能滞后，涉及启动行为时以当前代码和实际报错为准。

## 常用环境变量

| 变量 | 默认值或示例 | 用途 |
|------|----------------|------|
| `DB_URL` | `jdbc:mysql://localhost:3306/qq_chat?...` | MySQL 连接地址与库名 |
| `DB_USERNAME`、`DB_PASSWORD` | 模板为 `root` 与占位值 | 数据库账号，建议使用有目标库权限的专用账号 |
| `SERVER_PORT` | `8081` | 后端端口；修改后同步调整前端代理或其他访问入口 |
| `JWT_SECRET` | 至少 32 字符的随机值 | 登录令牌签名密钥 |
| `JWT_EXPIRATION` | `86400000` | 普通登录令牌有效期，单位毫秒 |
| `NAPCAT_API_URL`、`NAPCAT_TOKEN` | `http://localhost:6100`、占位值 | OneBot 接口和访问令牌；SnowLuma 也在 IM 接入页配置 OneBot 地址 |
| `NAPCAT_WEBHOOK_TOKEN` | 占位值 | OneBot 回调校验令牌 |
| `ASTRBOT_API_URL`、`ASTRBOT_TOKEN` | `http://localhost:6185`、占位值 | 后端调用 AstrBot 的地址与令牌 |
| `GPT_SOVITS_API_URL`、`GPT_SOVITS_TOKEN` | `http://localhost:8000`、可留空 | 语音推理服务；Token 留空表示不校验 |
| `ADMIN_INIT_PASSWORD` | 留空或自定义 | 首次创建 `admin` 时采用的初始密码，至少 8 位才有效 |
| `APP_REGISTRATION_ENABLED` | `true` | 是否开放自助注册 |
| `REGISTRATION_REQUIRE_INVITE` | `false` | 是否要求有效注册邀请码 |
| `REDIS_ENABLED` | `true` | 启用 Redis 共享状态；没有 Redis 时可设为 `false` 或让它故障回退 |
| `MAIL_ENABLED` | `false` | 是否启用邮件发送，用于找回密码 |
| `MAIL_HOST`、`MAIL_PORT`、`MAIL_SSL_ENABLED` | `smtp.qq.com`、`465`、`true` | SMTP 服务器与 TLS 设置，按邮件服务商修改 |
| `MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_FROM` | 按实际邮箱填写 | 发信账号、SMTP 授权码或密码、发件地址 |
| `MAIL_CODE_TTL_MINUTES` | `10` | 找回密码验证码有效期，单位分钟 |
| `APP_COOKIE_SECURE` | HTTPS 部署设为 `true` | 登录 Cookie 的安全传输要求 |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,...` | 允许携带登录态访问后端的前端来源 |
| `TRUSTED_PROXIES` | `127.0.0.1,::1` | 仅信任这些反向代理送来的客户端地址头 |
| `EMBEDDING_AUTO_START` | `true` | Embedding 是否参与管理员登录后的自动启动 |

QQ 官方消息窗口与主动消息频控由 `official.messaging.*` 配置，默认值和适用范围见下方「官方渠道的限制」。更多完整变量与注释见模板。

## 准备数据库并启动后端

1. 准备 MySQL 8.0 和 RabbitMQ。可使用现有实例，也可按仓库容器配置启动基础服务。RabbitMQ 虚拟主机、账号和密码要与后端变量一致。
2. 创建 utf8mb4 数据库，例如在 MySQL 中执行 `CREATE DATABASE IF NOT EXISTS qq_chat CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;`，并准备读写该库的账号。
3. 填写 `backend/.env`。表结构由 Flyway 管理，默认 `FLYWAY_ENABLED=true`、`JPA_DDL_AUTO=none`。后端首次启动会迁移到最新版本；旧部署升级前先备份数据库。
4. 进入后端目录启动：

```powershell
cd backend
mvn spring-boot:run
```

也可以在 `backend` 打包后运行生成的 `target/qq-ai-assistant-1.0-SNAPSHOT.jar`。默认接口地址是 `http://localhost:8081`。

5. 查看工作目录下的初始管理员密码文件。仅当数据库还没有用户名为 `admin` 的账号时才会创建它：
   - 设置至少 8 位的 `ADMIN_INIT_PASSWORD` 时，初始密码采用该值。
   - 未设置、留空或长度不足 8 位时，生成 16 位随机密码并写入 `data/initial-admin-password.txt`。从 `backend` 启动时文件位于 `backend/data/initial-admin-password.txt`。
   - 密码不会写入日志，日志只提示文件位置。首次登录后立即修改密码并删除该文件。

## 启动前端

另开终端，在 `frontend` 目录安装依赖并启动开发服务器：

```powershell
cd frontend
npm install
npm run dev
```

浏览器打开终端显示的本地地址，默认 `http://localhost:5173`。开发服务器将 `/api`、`/ws`、`/uploads`、`/images` 代理到 `localhost:8081`。生产部署若改变域名、协议或端口，要同时配置前端入口、后端端口、CORS、受信代理和 HTTPS Cookie。

## 配置 QQ 渠道

管理员登录后进入「IM 接入」。页面显示「当前生效」与「已保存但需重启」两种状态，保存渠道不会立即替换正在运行的连接。

- **NapCat**：管理员在组件控制或登录入口启动 NapCat，用机器人 QQ 扫码登录。NapCat 的 OneBot HTTP 地址与 Token 在配置管理或环境变量中维护，Webhook 令牌需与后端一致。
- **SnowLuma**：在 IM 接入页填写 OneBot HTTP 地址、Token、Webhook Token、WebUI 或 noVNC 地址，再保存。SnowLuma 的 HTTP 上报地址指向后端 `/api/napcat/webhook`，令牌与本页 Webhook Token 一致。Windows 本地版通过 WebUI 进程注入加载，Linux/Docker 可按配置使用 noVNC。远程登录凭据只提供给管理员。
- **QQ 官方机器人**：用户在「个人中心 → 官方机器人」填写并保存 AppID、AppSecret、名称与添加二维码或分享链接。管理员在「IM 接入」选中该机器人并设为 active，再重启后端。当前部署全站只启用一个 active 官方机器人。

选好并保存后重启后端，再回 IM 接入确认「当前生效」已更新。同一 QQ 账号不要同时连接两个注入端，也不建议并行启用多个 QQ 渠道。右侧「测试配置」会检查 OneBot 的连通与登录状态；官方渠道主要读取保存状态，仍需重启并查看当前渠道。

### 官方渠道的限制

- 当前已接入官方群文本、@、图片、TTS 语音、群图片和文件出站。单文件不超过 5MB；图片附带文字时拆成两条消息；文件可随群消息被动回复，未选回复对象时按主动消息发送。
- 被动回复默认窗口为 60 分钟，从观察到源消息起计算。主动消息本地默认 Bot 每分钟 30 条、单群每分钟 20 条、单群每日 1000 条，最终受 QQ 开放平台实际返回限制。
- 官方私聊在个人中心管理，群聊多选可合并为文字。其他成员撤回同步、原生合并转发发送、表情回应与戳一戳尚未接入。功能仍以开放平台权限和返回码为准。
- QQ 绑定验证码私信依赖 OneBot 渠道。官方群没有 QQ 号，使用「官方机器人」中的群身份绑定码，不把 QQ 绑定当作官方群接入前提。

## 管理员登录后的组件启动

组件由登录后的 `PluginEnsureService` 异步确保启动。自动启动只处理已启用且未关闭自动启动的组件，并叠加渠道条件：NapCat 仅在当前生效渠道为 NapCat 时自动拉起，SnowLuma 仅在当前渠道为 SnowLuma 时自动拉起。当前默认配置下 AstrBot、GPT-SoVITS、Embedding 等可按各自开关自动启动，实际以「组件控制」卡片徽标和服务端字段为准。前端启动命令不会启动这五个组件；若登录后仍停在已停止，先确认管理员身份和自动启动徽标。

## 检查服务是否正常

| 检查方式 | 能看到什么 | 注意 |
|----------|------------|------|
| 登录页「系统状态」或公开兼容接口 `GET /api/system/component-status` | 当前注册组件的探测结果 | 公开读取；字段来自探测，只说明进程或端口是否可达 |
| 管理员「系统管理中心 → 组件控制」 | 五组件运行状态、启停操作、错误详情、RAG 与运行指标 | 需要 ADMIN 账号 |
| 登录后调用 `GET /api/system/components` | 统一组件清单和完整状态 | 需登录；启停、重启接口仅 ADMIN |
| 管理员访问 `/actuator/health` | 后端及依赖健康汇总 | 仅管理员可读，不等同于 QQ 在线 |
| `GET /api/system/health` | 基础状态、时间及 NapCat 探测 | 公开端点，响应范围有限，不代表全部组件 |

端口探测成功不能证明 QQ 已登录、模型可用、向量索引已就绪。需要进一步检查时，到 IM 接入运行「测试配置」，在组件控制看错误信息，并在 IM 接入确认当前渠道。旧 `component-status` 为兼容保留，新接入使用 `/api/system/components`。

## 配置管理能改什么

登录后「配置管理」是运行时字段编辑器，支持搜索、按组保存、密钥脱敏和重启提示。当前服务端返回 AstrBot、GPT-SoVITS、MinIO、JWT 与 NapCat 配置分组。SnowLuma 的 OneBot 地址在「IM 接入」配置，Embedding 的自动启动由部署环境控制，邮件、注册门禁等继续使用环境变量或对应页面。配置管理不替代 `.env`，保存后若页面提示需要重启，按提示重启后端再验证。详细操作见[管理后台导览](admin)。

## 启动排错顺序

| 现象 | 优先检查 |
|------|----------|
| 后端启动即退出 | 必需变量是否为空；JWT 长度；MySQL、RabbitMQ 地址、账号与网络 |
| 页面打不开或接口跨域 | 前端是否运行；`SERVER_PORT` 与前端代理是否一致；`CORS_ALLOWED_ORIGINS` |
| 登录后组件未自动启动 | 当前账号是否为 ADMIN；卡片自动启动徽标；组件的 Home 路径和启动命令；错误详情 |
| OneBot 测试不可达 | 当前渠道对应的组件是否启动；API 地址与 Token 是否匹配；端口是否被占用 |
| OneBot 可达但未登录 | 对应渠道的 WebUI、二维码或 noVNC 登录状态；官方渠道检查 active 与重启 |
| 网页收不到新群消息 | 回调令牌、上报地址、机器人是否在群且登录；官方群权限与群身份绑定 |
| RAG 状态异常 | Embedding 是否运行、模型是否加载；必要时在组件页补索引，期间可降级关键词 |
| 找回密码邮件收不到 | `MAIL_ENABLED`、SMTP 授权码与 TLS；账号是否有唯一绑定邮箱 |
