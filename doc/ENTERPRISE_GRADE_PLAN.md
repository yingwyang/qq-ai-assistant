# 全项目企业级化计划（Enterprise Grade Plan）

> 本文档是**受版本管理的唯一计划源**，每轮交付后更新状态。
> 需求背景：**支付链路只做一处功能改动——把"支付用的二维码"换成按钮；其余内容全部对齐企业项目水准。**
> 详细 spec / tasks / checklist（更细的场景与行号证据）另存于 `.trae/specs/enterprise-grade/`（该目录不入库，仅本地参考）。

> **当前进度快照（2026-12-16，优先于下方历史基线）**
> - 企业级化批次 **0、A–G 全部完成**；后续批次 H 已交付：Embedding sidecar 组件控制、配置管理工作台/暖砂界面完善、**官方群出站图片/文件**、**官方被动窗口 60 分钟 + 主动消息本地频控**、**ChatInterface 拆分 5 个职责 composables**、**官方 TTS 合成前预检与超大文件渠道上限提示**。
> - 当前后端硬基线：`mvn -B -ntp test` **691 项**（690 通过 + 1 项可选真实 Redis 测试跳过，0 失败 0 错误）；前端 `npm run guard`、`npm run build`、`npm run budget` 通过（入口 **55.63KB / 60KB**）。最近提交：`ee8ef6a`（+1/+2/+3）、`82e3107`（TTS/提示加固）。
> - 仍待真实环境或后续迭代：官方群真实发送/线上错误码映射（缺线上凭据与 IP 白名单，当前仅单测 + mock HttpClient + 只读浏览器夹具）；官方撤回/私聊/合并转发发送/表情/戳一戳未实现；主动消息本地配额仅进程内、多实例不共享；`npm run e2e` 的 13 个浏览器用例按需全跑，本轮未声称已全量执行。完整能力/限制以 [README](../README.md) 与 [LIMITATIONS.md](LIMITATIONS.md) 为准。
> - 后续事项：系统页面与站内文档存在旧规则/旧组件/旧页面数漂移，评估与分阶段计划见 [CONTENT_UI_UPDATE_PLAN.md](CONTENT_UI_UPDATE_PLAN.md)；在本次 12-16 快照时该计划尚未实施，不改变本快照测试与交付状态。

> **内容更新快照（2026-12-17）**
> - [CONTENT_UI_UPDATE_PLAN.md](CONTENT_UI_UPDATE_PLAN.md) 的 **C0–C4 均已实施并验收**。C0–C2 统一密码规则、邀请码与找回提示、组件状态、渠道能力限制、自动启动徽标与积分/订阅/支付术语；C3–C4 逐篇复核并更新 26 篇站内文档、落盘文档防漂移与 85 个站内链接守卫、归档 `doc/README.md`、对齐 `doc/user-manual.md` 与根 README 索引，并补齐剩余可见人格/旧备份路径及文档窄屏样式。复核以现行代码纠正计费口径，不把官方机器人写成已真机验收。
> - 本轮前端 `guard`、`build`、`budget` 通过（入口 55.71KB / 60KB）；Edge Playwright 26 篇 `/docs` 全部打开、搜索/深链/暖砂深色与 390px 布局通过；本轮未改 Java，691 项后端测试基线保持不变，未声明重新执行。详细记录见 [CONTENT_UI_UPDATE_PLAN.md](CONTENT_UI_UPDATE_PLAN.md) 第七、八节。
> - 上方「2026-12-16」段落继续保留为上一轮交付快照。

## 一、支付链路约定（唯一功能改动）

排查结论：本项目**不存在任何支付二维码**（前端源码、`dist`、后端静态资源、`public/` 资源、git 历史全量检索，仅有 NapCat 登录二维码）。原支付链路为：

```
点击「立即购买」→ 浏览器原生 window.confirm → POST /api/subscriptions/purchase(MANUAL)
→ 订单 PENDING → 管理员后台「确认收款」→ PAID，发放积分与权益
```

本轮把"支付步骤"改为**按钮驱动**，其余业务语义不变（仍由管理员确认收款）：

| 步骤 | 实现 |
|------|------|
| 1 打开确认订单 | `PaymentDialog.vue`：套餐信息、金额明细（商品金额/优惠/应付）、支付方式按钮组、服务须知、协议勾选 |
| 2 提交订单 | 主按钮「确认支付 ¥金额」；未勾选协议时禁用；只提交一次 `paymentMethod=MANUAL` |
| 3 完成付款 | 弹窗第二步：订单号（可复制）、状态「待确认收款」、「查看订单详情」/「完成」 |

**硬约束**：支付界面不得出现二维码、收款码或扫码支付元素；未接入的在线支付通道置灰并标注「未开通」。

## 二、企业级差距（审计结论摘要，含证据）

后端只读审计（7 维度）+ 前端实测，评分：异常 3 / 校验 2 / 安全 3 / 事务并发 2 / 可观测 2 / 可维护 2 / 性能 2。

| 级别 | 问题 | 证据 |
|------|------|------|
| blocker | QQ 登录二维码图片接口公开（未登录可取，扫码=接管机器人账号），且 `qrcode-path` 泄漏服务器绝对路径 | `backend/.../config/SecurityConfig.java:161`、`security/JwtAuthenticationFilter.java:36`、`controller/SystemController.java:254,262` |
| high | JWT 明文随响应体回传，抵消 HttpOnly 防 XSS 价值 | `controller/AuthController.java:147-159` |
| high | 管理员降权不递增 `tokenVersion`，旧 token 最长 30 天仍可调调账/退款 | `controller/AdminController.java:155-188`、`common/SecurityHelper.java:102` |
| high | 先调 LLM 并落库回复、最后才扣费；0 余额可反复刷 | `controller/AstrBotController.java:1486-1503` |
| high | 15+ 处 `catch (Exception e) { return 400, e.getMessage() }`：500 降级为 400 且回显内部文本 | `controller/MessageController.java` 多处 |
| high | `grantPoints` 读-改-写无锁（`spendPoints` 有悲观锁）；`markPaid` 先查后改无幂等 | `service/CreditService.java:118-144`、`service/SubscriptionService.java:153-161` |
| high | 用户仪表盘 N+1（循环内两次查库） | `service/UserDashboardService.java:214-238` |
| medium | 33 个 `@RequestBody Map<String,Object>` 零校验（含可覆盖 `priceCents/pointsGranted` 的补单入口） | `controller/AdminOrdersController.java:132-165` 等 |
| medium | 分页无上限、钱包页一次 4 次查询、订单出参映射三处复制、套餐名硬编码 | `AdminController.java:64`、`CreditsController.java:127-149`、`SubscriptionsController.java:356-369` |
| medium | 无 Actuator、`/health` 不探 DB/MQ、初始管理员密码明文进日志、限流器非线程安全 | `pom.xml`、`SystemController.java:276`、`DataInitializer.java:57`、`RateLimiterService.java:15-38` |
| 前端 | 订单状态同一状态多种叫法（文档自己注明"文案略有差异"） | `docs/guide/subscription.md:98`（本轮已消除） |
| 前端 | 原生弹窗残留：`window.confirm`（消息删除、解绑 QQ）、`window.prompt`（复制回退） | `ChatInterface.vue:1557,1563`、`views/UserCenter.vue:926`、`SubscriptionDashboard.vue:965` |
| 工程 | 默认配置含开发者本机绝对路径与用户名；`index` chunk 1.16MB 未分割 | `backend/src/main/resources/application.yml`、`vite build` 警告 |

## 三、批次与状态

| 批次 | 范围 | 状态 |
|------|------|------|
| 0 | 支付步骤按钮化 + 订单状态文案单一事实来源（`frontend/src/config/orderStatus.js`）+ 订阅文档同步 + 验收脚本 | ✅ 已完成（`87bf3df`） |
| A | 安全收口：二维码接口收权、响应体去 token、Cookie `secure` 配置化、降权递增 `tokenVersion`、`User` 敏感 getter 加 `@JsonIgnore` | ✅ 已完成（本轮，见下） |
| B | 资金链路幂等与扣费顺序：`markPaid` 行锁、`grantPoints` 行锁、下单幂等键、AI/TTS 先扣后调 + 失败退费、签到冲突 `REQUIRES_NEW`、流水唯一约束 | ✅ 已完成（本轮，见下） |
| C | 异常与校验规范化：删宽 catch、Map 入参换 DTO + `@Valid`、分页上限统一、归属校验收口 Service | ✅ 已完成（C.1/C.2/C.3/C.4，见下） |
| D | 性能与静默异常：去 N+1、合并钱包页查询、消除 `catch { return null; }`、前端空 catch 补日志 | ✅ 已完成（见下） |
| E | 可观测与去重：Actuator + `/health` 探 DB/MQ、初始密码不落日志、限流器换 Caffeine、抽订单映射器、套餐名动态生成 | ✅ 已完成（见下） |
| F | 前端一致性：清除原生弹窗、空/加载/错误态统一、大 chunk 代码分割、无障碍、暗色主题覆盖 | ✅ 已完成（F.1~F.4，见下） |
| G | 文档与技能：`doc/` 与 `frontend/src/docs/` 全量对齐、运维坑写回技能 | ✅ 已完成（见下） |

## 四、验收基线（每轮必须全绿）

| 命令 | 基线 |
|------|------|
| `cd frontend && npx vite build && npm run budget` | exit 0；入口 `index` 包 **≤ 60KB**（2026-12-16 实测 **55.63 kB**，余量 4.38 kB；历史：2026-10-17 为 54.32 kB，阈值由 56 重标到 60）。由 `scripts/check-bundle-budget.mjs` 硬断言并已接入 CI——此前「≤51KB」只是本文档里的一行字，没有断言，所以 echarts 被静态 import 进 1141KB 那次无人发现 |
| `cd frontend && npm run guard` | exit 0（禁止原生弹窗 / 列表三态必须用 StatePanel；两个脚本均为纯源码扫描，已接入 CI） |
| `cd backend && mvn -B -ntp test` | **691** 项（690 通过 + 1 项可选 Redis 跳过；2026-12-16 实测） |
| `cd frontend && npm run e2e` | **13/13**（自动签 JWT → 预检服务 → 串行跑全部浏览器脚本 → 汇总；实测约 150s。前置：后端 8081 与前端 5173 已启动） |
| `node scripts/check-security-hardening.mjs <ADMIN_JWT> <baseUrl> <USER_JWT>` | **13/13**。⚠️ 断言随机器人登录状态分支：未登录 → 普通用户可拉二维码（200）；已登录 → 403 换号守卫（两种状态都实测过） |
| `node scripts/check-payment-flow.mjs <JWT>` | 18/18 |
| `node scripts/check-admin-shell.mjs <JWT>` | 18/18（首屏请求数 4） |
| `node scripts/check-admin-dark-theme.mjs <JWT>` | 15 页无问题（2026-12-16 脚本 TABS 核对） |
| `node scripts/e2e-admin-export.mjs <JWT>` | 26/26 |
| `node scripts/check-admin-last-admin.mjs <JWT>` | 14/14 |
| `node scripts/check-dashboard-charts.mjs <JWT>` | 6/6（用户中心 4 / 后台概览 3 / 资金流水 3 个 canvas） |
| `node scripts/check-dialog-a11y.mjs <JWT>` | 8/8 |
| `node scripts/check-error-state.mjs <JWT>` | 4/4 |
| `node scripts/check-shared-states.mjs` / `check-no-native-dialogs.mjs` | 通过（源码扫描类守卫） |
| `GET /actuator/health`（ADMIN cookie） | 200 且 `components.db`/`components.rabbit` 为 UP |

> 环境：`CHROME_PATH='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'`；ADMIN JWT 与浏览器路径现在都由 `npm run e2e` 自动处理（现签令牌 + 自动查找 Edge/Chrome），只有单独手跑某个脚本时才需要按技能 `qqai-verify` 手工准备。

## 五、程序收尾（批次 0~G 全部完成）

| 维度 | 起点 | 终点 |
|------|------|------|
| 支付链路 | 点击购买弹浏览器原生 `confirm`，用户文档无按钮式流程 | `PaymentDialog` 按钮驱动（协议门禁 + 结果态），全程无二维码；订单状态文案由 `config/orderStatus.js` 单一来源 |
| 安全 | 匿名可拉机器人登录二维码；JWT 明文回 body；降权不失效旧 token | 二维码三入口收权 ADMIN；响应体去 token；`tokenVersion` 递增；`User` 敏感 getter `@JsonIgnore`；Cookie `secure` 配置化 |
| 资金正确性 | 先查后改、无锁发放、先调模型后扣费、TTS 退费失效 | 订单/账户行锁 + 下单幂等 + 扣费前置门禁 + TTS 失败精确退费；并发用例证明"撤掉锁就失败" |
| 异常与校验 | 23 处回显内部异常文本；资金入口 `Map` 裸收；分页无上限 | 异常统一安全文案 + 正确状态码；管理端 DTO 边界校验；`PageLimits` 上限 200；归属校验收口 Service |
| 性能与可观测 | 2×群数 次 SQL；钱包页 4 次查询；静默吞异常；无 Actuator | 批量聚合替代 N+1；合计合并为一条 SQL（带等价性断言）；静默 catch 清零；Actuator 探 DB/MQ；限流器换 Caffeine |
| 前端一致性 | 原生弹窗、入口包 1141KB、错误态与空态同貌、弹窗无键盘支持 | 原生弹窗清零；入口包 51KB；`StatePanel` 三态 + 重试；弹窗 aria/Esc/焦点管理 |
| 文档与可验证性 | 文档与实现多处不符；验收靠人眼看 | 文档全量同步；**11 个前端验收脚本 + 后端 210 项测试**，其中 4 个源码扫描守卫把约定固化成构建红灯 |

### 批次 G 交付明细（文档与技能同步）

| 项 | 改动 | 证据 |
|----|------|------|
| G.1 | 初始管理员密码的**输出方式**变更同步到全部文档（原文档写"控制台打印随机密码"）：`doc/README.md`（3 处，含示例日志块改为新格式）、`doc/user-manual.md`、`frontend/src/docs/getting-started/system-config.md`（2 处，并补 `APP_COOKIE_SECURE` 变量）、`frontend/src/docs/development/deployment.md` | 复查全仓库已无"密码见日志/打印随机"表述 |
| G.2 | Actuator 进入文档：`api-reference`（新增 `/actuator/health`、`/actuator/metrics` 两行，并标注公开的 `/api/system/health` 只探 NapCat）、`architecture`（权限矩阵加 `/actuator/**` = ADMIN）、`system-config`（依赖健康核对表新增一行）、`troubleshooting-playbook`（新增依赖健康排查命令） | 4 个文档文件 |
| G.3 | `doc/CODE_WIKI.md` 补齐本轮新增件：`StatePanel.vue`、`PaymentDialog.vue`、`ConfirmDialog` 能力说明，并新增「前端验收脚本」小节（11 个脚本及其校验内容） | CODE_WIKI 组件表 + 新小节 |
| G.4 | 技能 `qqai-verify` 全量刷新：三层验收补全 11 个脚本与依赖健康检查、后端测试基线 163→**210**、新增 7 条实测坑（yml 多文档陷阱、Vite 掉线、沙箱 `Start-Process` EPERM、`Copy-Item` 还原导致 Maven 跳过重编、别盲探接口路径、`-Dtest` 用逗号、列表页三态与弹窗规范） | `~/.dsh/skills/qqai-verify/SKILL.md`（67 行） |

### 批次 A 交付明细（安全收口）

| 项 | 改动 | 证据 |
|----|------|------|
| A.1 | 三个二维码入口（`/api/system/napcat/qrcode`、`qrcode-path`、`qrcode-image`）从 `permitAll` 收为 `ROLE_ADMIN`；`qrcode-image` 从 `JwtAuthenticationFilter.PUBLIC_PATHS` 移除 | `config/SecurityConfig.java`、`security/JwtAuthenticationFilter.java`；实测匿名 401 / 普通用户 403 / ADMIN 200 |
| A.2 | `AuthResponse` 移除 `token` 字段，JWT 只走 HttpOnly Cookie | `dto/auth/AuthResponse.java`、`controller/AuthController.java`；单测断言记录组件与 JSON 均无 token |
| A.3 | Cookie `secure` 由 `app.cookie.secure`（`APP_COOKIE_SECURE`）控制，生产置 true | `config/AppCookieProperties.java`、`application.yml` |
| A.4 | 角色变更递增 `tokenVersion`，被降权者的旧令牌立即失效 | `service/UserService.updateUserRole`；单测断言 0→1→2 |
| A.5 | `User.getPassword()/getToken()` 加 `@JsonIgnore`，防实体出参泄漏 | `entity/User.java`；单测断言序列化不含密钥 |
| A.6 | 前端同步收口：用户菜单二维码仅管理员可见、`LoginModal` 非管理员只给指路、用户中心不再为普通用户请求二维码 | `components/UserMenuPopover.vue`、`components/LoginModal.vue`、`views/UserCenter.vue` |
| A.7 | 新增可复用安全回归脚本 `frontend/scripts/check-security-hardening.mjs`（10 项） | 本轮实测 10/10 |

**为什么 `qrcode` 与 `qrcode-path` 也要收权**：原先它们只要求「已登录」，任何普通用户都能读到机器人二维码与服务器绝对路径；二维码本身即账号接管凭据，因此三者必须同一权限。
**为什么状态接口保持公开**：`login-status`、`component-status` 只返回布尔量，且登录页在 Cookie 过期时仍需显示组件状态灯（见 `docs/development/architecture.md` 的白名单说明）。

> **A.1 回调（2026-09-24）**：`ROLE_ADMIN` 收得太紧——普通用户拿不到二维码，实际表现是「普通用户登录不了 QQ」。现改为 **`authenticated()`**：匿名仍 401（保住了当初要堵的账号接管面），登录用户（含普通用户）可读，前端 `UserMenuPopover`/`LoginModal` 的二维码区同步对所有登录用户开放；组件启停保持 ADMIN-only。同步更新 `SecurityHardeningTest`、`check-security-hardening.mjs` 与权限矩阵文档。

> **追加功能：媒体保留策略「超过 N 天自动删除」开关（2026-09-24）**
>
> 补上媒体生命周期里缺的一环：此前只有「管理员手动按类型清理」，没有任何按时间的保留策略。
>
> - **运行时开关**：`file.retention.enabled`（**默认关闭**）+ `file.retention.days`（默认 90 天），
>   后台「数据维护 → 媒体管理」可改，保存即生效并落盘 `data/application-override.properties`（重启仍生效）；
>   `file.retention.cron` 与 `file.retention.types` 只走配置（cron 只在启动时注册一次）。
> - **年龄口径 = 文件修改时间**，与「媒体管理」列表的时间筛选同一口径——避免出现「列表里看着才 3 天、定时任务却按 100 天删掉」。
> - 新增 `FilePurgeService.purgeMediaOlderThan()` 与 `previewRetention()`：
>   **预览与实删共用同一次扫描**（同一个 `collectMediaFiles` + 同一个 cutoff），所以「预览说会删 N 个」与「实际删掉 N 个」不会对不上。
>   顺带把 `purgeMedia` 的删除循环抽成共享的 `deleteCollectedFiles`，三条删除路径不再各写一遍。
> - **复用既有删除语义**：头像目录保护（`isAvatarPath`）、`file_records` 置 inactive、引用消息软删除、审计留痕
>   （新增动作 `FILE_RETENTION_PURGE`，**仅在真的删了文件时记录**——每日任务若每次都记「无文件被清理」，审计表一年白涨 365 行）。
> - **定时任务** `MediaRetentionScheduler`：默认每天 **4:00**（避开 2:00 的消息归档/订阅过期、3:00 的归档清理）；
>   开关关闭时**连目录扫描都不做**，异常全部 catch 住不影响后续调度。
> - **配套手动执行** `POST /api/admin/media-retention/run`：与归档功能的「preview + manual」是同一对搭配；
>   没有它，这个功能只能等到凌晨 4 点才能验收。
> - **守卫**：新增 `MediaRetentionTest` **9 项**（纯 JUnit、毫秒级，刻意不用 `@SpringBootTest` 以免每方法重建上下文 60s）：
>   只删超期、头像保留、FILE 类型不在自动清理范围内、天数下界收敛到 1 天（传 0 不会误删刚收到的媒体）、目录不存在安全返回、开关默认关闭、天数区间收敛。
>
> > 未做（有意）：客户端本地缓存媒体（分账号分 QQ 存浏览器侧、用户主动删除）。评估结论是**可行但它是缓存不是权威副本**
> > ——浏览器配额/驱逐/Safari 7 天/无跨设备四条硬约束下，「用户主动删除」无法成为唯一删除路径。
> > 本轮只做后端这一半，因为它与前端解耦、独立就有价值。

### 批次 B 交付明细（资金链路幂等与扣费顺序）

| 项 | 改动 | 证据 |
|----|------|------|
| B.1 | 新增 `SubscriptionOrderRepository.findByOrderNoWithLock`（`SELECT … FOR UPDATE`）；`markPaid`、`refundOrderWithRatio`、`cancelOrder` 改为行锁取单 | 两线程并发确认同一订单：只成功 1 次、只有 1 条购买流水、积分只发一次 |
| B.2 | `CreditService.grantPoints` 先锁账户行（新增私有 `lockOrCreateAccount`：存在则锁，不存在则先初始化再锁） | 6 线程并发各发 10 分：0 失败、余额精确 +60（原先抛 `OptimisticLockingFailureException` 丢更新） |
| B.3 | `createOrder` 开头对该用户账户行加锁，把 60 秒幂等窗口的查询与写入收进同一把锁 | 3 线程并发下单：同一订单号、库里只有 1 单（原注释自认"极端并发可能仍生成两单"） |
| B.4a | 新增 `CreditService.assertChatAffordable`：调用大模型**之前**做余额门禁（管理员免费 / 月度配额 / 每日封顶任一命中即放行，只有确定要付费且余额 < 1 才拒） | `AstrBotController` 在 `postForEntity` 前调用；单测覆盖 0 余额被拒、有余额放行、管理员免费 |
| B.4b | TTS 扣费写入 `requestKey` 作为 `relatedId`，合成失败按该键精确退费（原实现 relatedId=null，`refundForTts` 永远找不到原流水） | `SystemController` 合成异常时调用 `refundForTts`；单测：扣费→退费余额回补、重复退费幂等 |
| B.5 | `signInToday` 改为「先锁账户行 → 再判断今日是否已签到」；唯一约束冲突兜底不再在已中毒事务里查询（旧实现会抛 `UnexpectedRollbackException`） | 2 线程并发签到：1 成功 1 抛 `ALREADY_SIGNED_IN`，签到记录 1 条 |
| B.6 | **驳回审计建议**：`credit_transaction(user_id,type,related_id)` 唯一约束在本项目**不可行** —— 真实数据已有 16 组重复（`AI_CHAT`/`AI_ANALYZE` 的 relatedId 是会话号/群号，天然可重复）。改用「订单行锁 + `refund:{orderNo}` 幂等键」保证退款幂等 | MySQL 实测 `GROUP BY user_id,type,related_id HAVING COUNT(*)>1` = 16 组 |

**反向验证（证明测试能抓到缺陷）**：临时把 `markPaid` 换回无锁查询、`grantPoints` 换回 `ensureAccount` 后，两个并发用例**双双失败**（`Tests run: 2, Failures: 2`）；恢复行锁后全绿。新增 `MoneyPathConcurrencyTest` 8 项（并发确认收款 / 并发发放 / 并发签到 / 并发下单 / TTS 退费 / 余额门禁 / 退款幂等 / 取消与确认互斥）。
**踩坑记录**：用 `Copy-Item` 从备份还原源码会保留旧时间戳，Maven 增量编译会因此**跳过重编**（全量测试实际跑的是变异后的字节码，出现 2 个假失败）→ 还原后必须 touch 源文件时间戳或 `mvn clean`。

### 批次 C 交付明细（进行中）

| 项 | 改动 | 证据 |
|----|------|------|
| C.1a | `MessageController` 16 处「catch → 400/503 + `e.getMessage()`」全部改为：**业务异常（`BizException`）原样上抛** + 未预期异常 `log.error` 后抛安全文案的 `BizException`（不再把内部异常文本回显给客户端、不再把 500 伪装成 400） | `log.error("上传失败", e)` + `BizException(500, "FILE_UPLOAD_FAILED", "文件上传失败，请稍后重试")` |
| C.1b | `PersonaController` 7 处 `return badRequest().body(Map.of("error", e.getMessage()))` 同样改造（并统一回 `ApiResponse` 信封）；AstrBot 上游异常改 502 | 残留 `Map.of("error", e.getMessage())` = 0 |
| C.1c | `BackupController` 删除备份的 `FileNotFoundException/IllegalArgumentException/Exception` 三分支改为 404/400/500 的 `BizException`；`GroupController` 发送被拒改为「审计留痕 + 原样上抛」；`SystemController` 切换角色改为「日志 + 安全文案」 | 守卫测试全绿 |
| C.1d | 新增**架构守卫测试** `ErrorLeakGuardTest`：源码扫描禁止（a）控制器回显 `e.getMessage()`（b）控制器把用户可控 size 直接交给 `PageRequest.of(page, size)`；并断言 `PageLimits` 边界 | 该测试首跑即抓出 `BackupController`/`GroupController`/`SystemController` 三个漏网文件，修完 3/3 通过 |
| C.3 | 新增 `common/PageLimits`（`clampSize` 上界 200、`clampPage` 下界 0）并替换 5 处用户可控分页：`AdminController`（用户列表）、`LogController`（审计日志）、`MessageController`（媒体列表）、`AstrBotConversationService.getConversations/getConversationMessages` | 守卫测试规则二 |
| C.2 | 新增三个管理端 DTO + `@Valid`：`ManualCreateOrderRequest`（补单：`pointsGranted` ≤ 1000 万、`durationDays` 1~3650、`priceCents` 0~100 万、字段长度上限）、`CreditAdjustRequest`（调账：`amount` ±1000 万）、`CashEntryRequest`（记账：金额 0.01~9999999、两位小数、direction 白名单）；三个端点不再吃 `Map<String,Object>`，历史 `*Override` 别名字段一并去掉（前端发的一直是规范字段名）；删除手工 `parseCashAmount`（旧实现会把原始输入回显到错误信息） | `dto/admin/*.java`；新增 `AdminInputValidationTest` 5 项（缺字段/超上限/负数/非法方向/统一信封） |
| C.4 | 归属校验收口：新增 `SubscriptionService.getOrderForUser`（未登录或非本人一律 403 `FORBIDDEN_ORDER`，不区分"不存在/不是你的"以防探测订单号）、`cancelOrderAsUser`（行锁 + 严格归属 + 状态校验三合一，管理员路径 `cancelOrder` 复用同一内部方法）、私有 `requireOrderOwner` 统一 `requestRefund`/`disputeOrder` 的归属判定；`SubscriptionsController` 的详情/取消端点不再自行查找与比对 | 新增 `OrderOwnershipTest` 5 项（详情/取消/退款/申诉越权 + 未登录 + 订单不存在的 404 语义 + 越权后状态不变） |

### 批次 D 交付明细（性能与静默异常）

| 项 | 改动 | 证据 |
|----|------|------|
| D.1a | `UserDashboardService.getGroupRanking` 去掉 N+1：原来「每群一次 COUNT + 一次查群名」= 2×群数 次 SQL，改为一次 `GROUP BY` 聚合 + 一次 `IN` 批量取群名，内存合并排序；失败从静默返回空改为 `log.warn` | 新增 `MessageRepository.countActiveMessagesByGroupIds`、`GroupRepository.findByGroupIdIn` |
| D.1b | `MessageService.getRecentGroupsForUser` 去掉「逐绑定 QQ 查询」的 N+1（新增 `GroupRepository.findByOwnerQqInAndActiveTrue`，并按 groupId 去重） | 一次 IN 查询替代 N 次 |
| D.1c | `DashboardService` 管理端排行在非区间口径下对 Top-10 群逐个 COUNT → 改为一次 `countActiveMessagesByGroupIdsOnly` 批量聚合 | 10 次 SQL → 1 次 |
| D.2 | 钱包页收入/支出合计合并为**一条**聚合 SQL（新增 `CreditTransactionRepository.sumIncomeAndSpendByFilters` 与 `CreditService.sumIncomeAndSpend`，`@Transactional(readOnly=true)`）；分页统一走 `PageLimits` | 新增断言：合并结果与旧 `sumIncome`/`sumSpend` 完全一致（`MoneyPathConcurrencyTest.combinedIncomeSpendSumMatchesLegacyQueries`） |
| D.3a | 后端静默 catch 清零：`AdminOrdersController`/`AdminCreditsController` 的日期与枚举解析、`SubscriptionService.parseStatuses`、`CreditsController` 日期解析、`MessageController`（群类型/数字/日期解析）、`BackupService`、`FilePurgeService`、`MediaDownloadService`（含安全判定 fail-closed 改 WARN）、`AstrBotController` SSE 行解析、`SystemController` 端口探测（debug 级） | 全部补 `log.warn/debug` 带上下文；`MediaDownloadService` 安全判定失败按阻断处理并留 WARN |
| D.3b | 守卫测试新增规则三：`controller`/`service` 包内禁止「catch 体里直接 return 或空 catch」 | `ErrorLeakGuardTest.noSilentCatchInControllerAndService`——该规则首跑即抓出 5 个文件 6 处漏网点 |
| D.4 | 前端空 catch 清零：`services/api.js`（登出通知、错误体解析）、`UserCenter.vue`、`SubscriptionDashboard.vue`（头像解析/详情加载/用户信息刷新）改为 `console.warn`／`logger.warn`／`logger.debug` | 前端扫描 0 处残留 |

### 批次 E 交付明细（可观测与去重）

| 项 | 改动 | 证据 |
|----|------|------|
| E.1 | 引入 `spring-boot-starter-actuator`：`/actuator/health` 现在会探测 **MySQL（db）与 RabbitMQ**（原先 `/api/system/health` 只探 NapCat 端口，数据库挂了仍返回 ok）；`show-details=always` 便于排障；**该端点收权为 `ROLE_ADMIN`**（依赖详情不对外） | `pom.xml`、`application.yml`（含测试 yml）、`SecurityConfig`；`ActuatorHealthSecurityTest` 3 项：匿名 401 / 普通用户 403 / ADMIN 可见 `db` 组件明细 |
| E.2 | 初始管理员密码**不再写入日志**：随机密码落一次性文件 `backend/data/initial-admin-password.txt`（该目录已在 .gitignore），日志只提示文件路径与"立即改密并删除"；由 `ADMIN_INIT_PASSWORD` 提供时无需落盘 | `config/DataInitializer.java` |
| E.3 | 限流器重写为 Caffeine 固定窗口：旧实现 `ConcurrentHashMap<String, ArrayDeque<Instant>>` 的 `ArrayDeque` 非线程安全（并发清理/写入竞态可绕过限流）且空 key 清理不可靠会内存泄漏；新实现用原子计数 + `expireAfterWrite` 自动过期，不同窗口长度分桶 | `common/RateLimiterService.java`；`RateLimiterServiceTest` 4 项（含 8 线程 ×80 次请求恰好放行 50 次的精确性断言） |
| E.4 | 新增 `SubscriptionOrderMapper`：把原先在 `SubscriptionsController` 与 `AdminOrdersController` 各写一份的 `orderToMap`/`planTierToName`/`refundStatusName`/`extractMeta` 收敛为单一实现，用户端 `toUserView`、管理端 `toAdminView`（多 clientIp/userAgent/disputeReason/metadata 派生字段） | `service/SubscriptionOrderMapper.java`；`SubscriptionOrderMapperTest` 4 项（用户端不泄漏管理员字段、管理端解析 metadata、退款状态文案） |
| E.5 | 套餐名动态化：`直购积分·N` 不再硬编码，改读「规则配置」的 `plan*Credit`（与订阅页 `/subscriptions/plans` 的口径一致），规则读取失败时退回默认值 | 断言"改规则 → 展示名同步变化"（`直购积分·7777`） |

> 说明：`txToMap` 仍在 3 个控制器各有一份（字段略有差异），本轮未合并，列入批次 F 的收尾项。

**踩坑记录（已固化为守卫测试）**：`application.yml` 后半段有一个 `---` 分隔的 **dev profile 文档**，写在分隔符之后的配置只在 `--spring.profiles.active=dev` 时生效。本次把 `management:` 段误写在分隔符之后，默认 profile 下 `/actuator` 只暴露了 health 且没有依赖详情（启动日志显示 "Exposing 1 endpoint(s)"），排查花了几轮。修法：把 `management:` 移到第一个文档，并新增 `ApplicationYamlStructureTest` 断言「management 段与安全相关配置必须位于第一个 YAML 文档」。

**E 批次最终验收**：`mvn -B -ntp test` **207/207**；实测 `/actuator/health` 匿名 401、普通用户 403、ADMIN 返回 `db`(MySQL) + `rabbit`(4.2.4) + `diskSpace` + 探针状态；`/actuator/metrics` 200。

### 批次 F 交付明细（前端一致性，进行中）

| 项 | 改动 | 证据 |
|----|------|------|
| F.1 | 原生弹窗清零：`ChatInterface` 删除消息的两步确认改 `ConfirmDialog`（第一步"下一步"、第二步"同时删除媒体 / 仅删除消息"）；`UserCenter` 解绑 QQ 改 `ConfirmDialog`（带确认按钮文案）；`SubscriptionDashboard` 复制回退去掉 `window.prompt`，改为提示手动记录 | 新增守卫脚本 `scripts/check-no-native-dialogs.mjs`（去注释后扫描，`window.confirm/alert/prompt` 计数为 0，失败即退出 1） |
| F.3 | 代码分割：① `main.js` 不再全局注册 `<v-chart>`（原先 `import { VChart } from './config/echarts'` 把整个 echarts 打进入口），改由 `UserCenter`/`CreditsDashboard` 局部注册；② 路由**全量懒加载**（`LoginPage`/`HomeView`/`UserCenter` 之前是静态 import）；③ `vite.config.js` 用 rolldown 支持的**函数式** `manualChunks` 显式拆出 `echarts`(含 zrender/vue-demi) 与 `markdown`，警告上限调整到 700KB 并注明理由 | 入口包 **1141KB → 51KB**；产物：`echarts` 655KB、`DocView` 297KB、`HomeView` 192KB、`markdown` 126KB、`UserCenter` 99KB、`AdminView` 94KB |
| F.3 验证 | 新增 `scripts/check-dashboard-charts.mjs`：预检两个 dashboard 接口 200，再断言三个图表页各自渲染出 canvas（用户中心 4、管理后台概览 3、资金流水 3），并过滤"后端瞬时不可用"噪音 | 6/6 通过（此脚本的价值：懒加载 echarts 后"页面白屏但没人发现"的风险被自动化兜住） |

> 说明：`txToMap` 的三个副本已在本轮收尾（见下）。

| F.4 | 共享确认弹窗补齐无障碍与键盘操作：`role="alertdialog"` + `aria-modal` + `aria-labelledby/describedby`、打开后焦点进入弹窗（默认聚焦确认按钮）、关闭后焦点归还触发元素、Esc 关闭；新增 `scripts/check-dialog-a11y.mjs` 用真实浏览器断言上述 6 项 | `ConfirmDialog.vue`；脚本 8/8 通过（含"焦点归还到 btn-action delete"） |
| F.2（部分） | `txToMap` 三个副本收敛为 `CreditTransactionMapper`：`toMap`（用户端/订单详情，10 字段契约）与 `toAdminCashView`（管理端资金流水，额外三列现金字段，无现金时显式 null 防前端列错位）；新增 `CreditTransactionMapperTest` 3 项固定出参契约 | 实测用户端与管理端流水接口字段齐全；`mvn test` **210/210** |
| F.2（状态统一） | 新增 `components/common/StatePanel.vue`：**一个组件承载 loading / empty / error 三态**（错误态独立图标与警示色、可挂「重试」CTA、`compact` 供表格行内使用）。迁移 7 个管理列表页 + `AdminView` 抽屉 + 用户端订阅页共 **19 处**状态渲染，删除页面内散落的 `audit-loading`/`audit-empty`/`orders-*` 样式；**关键修复：原先错误态复用空态样式，接口失败显示"暂无数据"** | 新增守卫 `scripts/check-shared-states.mjs`（组件能力 + 9 个列表页必须引用 + 旧 class 零残留；首跑即抓出 `CreditsDashboard` 遗留选择器与 `admin-shared.css` 注释）；新增 `scripts/check-error-state.mjs`：拦截接口伪造 500 → 断言错误态与重试按钮 → 恢复接口点重试 → 列表恢复，**4/4 通过** |

> F.2 范围说明：统一的是**列表页**状态（管理端列表 + 用户端订单列表）。聊天区（`ChatInterface`）的空/加载是占满整屏的占位布局、并带自定义图标，语义与列表行不同，保留原实现并在本文件记录，避免为"一致"而牺牲该处布局。

## 附录、历史验收基线（企业级化收尾阶段记录，当前口径以顶部快照与第四节为准）

| 命令 | 基线 |
|------|------|
| `cd frontend && npx vite build` | exit 0 |
| `node scripts/check-security-hardening.mjs <ADMIN_JWT> <baseUrl> <USER_JWT>` | 10/10（批次 A 起） |
| `node scripts/check-payment-flow.mjs <JWT>` | 18/18 |
| `node scripts/check-admin-shell.mjs <JWT>` | 18/18 |
| `node scripts/check-admin-dark-theme.mjs <JWT>` | 14 页无问题 |
| `node scripts/e2e-admin-export.mjs <JWT>` | 26/26 |
| `node scripts/check-admin-last-admin.mjs <JWT>` | 14/14 |
| `cd backend && mvn -B -ntp test` | **179** 项（批次 B 起；批次 C 起会继续增长） |

> 环境：`CHROME_PATH='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'`；ADMIN JWT 见技能 `qqai-verify`。
