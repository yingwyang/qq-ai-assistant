# qq-ai-assistant 安全与性能整改记录（2026-10-15）

> **范围**：后端全量代码审查（约 173 个 Java 文件）+ 按优先级修复 + 前端一处 XSS 消毒。
> **产出**：修复 11 项（安全 6 / 性能 3 / 上传与验证码 2），新增 80 个测试用例，改动 32 个文件
> （29 个已跟踪文件修改 + 3 个新增主代码 + 14 个新增测试类，`+820 / −240`）。
> **状态**：全部改动**已编译、已测试、尚未提交**；后端需重启才生效（见第 7 节）。

---

## 1. 一句话结论

本轮把审查清单里**全部高危项**和**性能项**清零：媒体访问鉴权、二维码换号守卫、限流 IP 伪造、
登出令牌复活、SSRF 重定向绕过、回调群归属校验六项安全问题全部修复；
JWT 过滤器每请求开销、整群消息全量加载、HTTP 客户端无超时三项性能问题全部修复，
其中顺带查出并修掉两个隐藏缺陷（群类型识别取错样本方向、AI 分析选中消息 N+1 查询）。

**没有砍掉任何产品能力**：二维码方案按「登录 vs 换号」区分，普通用户扫码登录 QQ 的能力完整保留
（既有测试 `SecurityHardeningTest` 中「普通用户必须能拿到二维码」用例仍然通过）。

---

## 2. 环境与技术基线

| 项 | 值 |
|---|---|
| 仓库 | `D:\ai\Documents\qq-web\qq-ai-assistant` |
| 后端 | Spring Boot 3.2 / Java 17 / JPA（生产 MySQL、测试 H2）/ RabbitMQ / MinIO |
| 认证 | JWT + HttpOnly Cookie `qqai_token`，claims 含 `uid` / `tv`（`users.token_version`）/ `jti` |
| 前端 | Vue 3 + Vite 8 + markdown-it + DOMPurify |
| 后端运行方式 | `-cp backend\target\classes`（**非** `java -jar`），`mvn compile` 后重启即生效，无需 `package` |
| 启动器 | `D:\ai\Documents\qq-web\qqai-launcher\`（与仓库**同级**，不在仓库内） |
| 编译/测试 | `mvn -o -DskipTests compile` / `mvn -o -Dtest=<类名> test` |

---

## 3. 审查发现的隐患（整改前清单）

按严重程度排列，编号贯穿全文：

| 编号 | 级别 | 问题 |
|---|---|---|
| 1 | 高 | `/images/**`、`/uploads/**` 为 `permitAll`，聊天媒体无需登录即可访问；`MessageController#downloadFile` 的群权限校验被静态映射绕过 |
| 2 | 高 | 登出黑名单 TTL 固定取 `jwt.expiration`(24h)，而「记住我」令牌有效期 30 天 → 24h 后旧令牌复活 |
| 3 | 高 | `resolveClientIp` 无条件信任 `X-Forwarded-For` → 登录/注册限流可被伪造头绕过 |
| 4 | 高 | 二维码接口仅需 `authenticated`，已登录状态下任何人都能顶号（原建议「收口为 ADMIN」会砍掉产品能力，见 4.2） |
| 5 | 高 | `MediaDownloadService#downloadFromUrl` 用 `HttpURLConnection` 默认跟随重定向，SSRF 校验只覆盖首跳 |
| 6 | 中 | `/api/astrbot/callback` 无群 ACL，登录用户可伪造任意群消息入库，且 payload 全文 INFO 日志 |
| 7 | 中 | `file.upload.allowed-types` 是死配置（无代码引用），扩展名与 Content-Type 客户端可控 |
| 8 | 中 | `FilePurgeService` 每删一个文件执行一次 `content LIKE '%path%'` 全表扫描 |
| 9 | 中 | `/api/messages/group/{id}` 与 `/api/astrbot/analyze` 全量加载整群消息（无 limit） |
| 10 | 中 | `QqVerificationService` 内存 Map 不回收 + 缺账号级限额（可当私信骚扰通道） |
| 11 | 低 | 前端 `DocView.vue` 的 `v-html` 直接渲染 `md.render` 结果，未过 DOMPurify |
| — | 性能 | `JwtAuthenticationFilter` 每请求 1 次 DB 查询 + 6 次 JWT 签名校验；多处 `new RestTemplate()` 无超时 |
| — | 配置 | `ddl-auto: update` + Flyway 空跑、`.env` 明文密钥、MinIO 弱口令、JWT secret 含特殊字符 |

---

## 4. 已完成的修复

### 4.1 聊天媒体完全公开（编号 1，高）

**根因**：`SecurityConfig` 中 `/images/**`、`/uploads/**` 为 `permitAll`，而 `WebMvcConfig` 把这两个前缀
映射为静态资源目录。于是「拿到 URL 就能看图」——`MessageController#downloadFile` 里写好的群权限校验
因为请求根本不走控制器而被完全绕过。

**修复**：新增 `config/MediaAccessFilter`（`OncePerRequestFilter`）做**对象级授权**：

| 路径 | 规则 |
|---|---|
| `/uploads/avatars/**` | 公开（头像展示场景不变） |
| 匿名访问其它媒体 | **401** |
| ADMIN | 全量放行 |
| `/images/<mediaType>/<groupId>/...` | 校验「绑定 QQ 是否拥有该群」，非群主 **403** |
| `/uploads/tts/<userId>/...` | 仅生成者本人（TTS 语音不再互看） |
| 其余 `/uploads/**`（chat-tmp / outbound / temp / archive） | 仅 ADMIN |
| 含 `..` / `%2e` / `\` / `//` 的路径 | 授权前直接 **400**（防止 `.../<自己的群>/../../uploads/tts/<他人>/x.wav` 穿越） |

配套改动：
- `SecurityConfig`：两个前缀改为 `authenticated()`；`addFilterAfter(mediaAccessFilter, JwtAuthenticationFilter.class)`
  （必须挂在 JWT 之后，否则上下文为空会把所有媒体判成 401）；
  并用 `FilterRegistrationBean#setEnabled(false)` 阻止容器层重复注册。
- `GlobalExceptionHandler`：新增 `NoResourceFoundException` / `NoHandlerFoundException` → **404**
  （原先落兜底 handler 变 500 + ERROR 堆栈，缺图/头像兜底都会刷日志）。

**关键结论**（后续排查须知）：前端媒体 URL 是 host-only cookie + localhost 同站（SameSite 忽略端口），
`<img>/<audio>` 同源或同站请求会自动携带 `qqai_token`，**开启鉴权不会导致媒体加载失败**。
已核对前端全部媒体引用方式，确认没有任何地方用 JS `fetch` 拉媒体。

### 4.2 二维码接口——区分「登录」与「换号」（编号 4，高）

**方案取舍**：原建议「收口为 ADMIN」被否决——会直接砍掉普通用户扫码登录 QQ 的能力，
且代码库里已有 2026-09-24 的同名回退记录（见 `SecurityHardeningTest`）。
经确认产品前提（普通用户需扫码登录，但不需要主动换号），最终采用**区分登录与换号**：

| 场景 | 处理 |
|---|---|
| 机器人**未登录** QQ，任何登录用户拉二维码 | 放行（登录能力不变） |
| 机器人**已登录** QQ，普通用户再拉（顶号换号） | **403**「机器人当前已登录 QQ，更换登录账号需要管理员权限」 |
| 机器人**已登录** QQ，ADMIN 拉（管理员换号） | 放行 |
| 同一用户高频调用 | **429** 限流（20 次/分） |

**实现要点**：
- `SystemController` 新增 `guardQrCodeAccess(action, auditSuccess)`，三个入口
  （`/napcat/qrcode`、`/qrcode-path`、`/qrcode-image`）统一接入。
- **刻意不加登录状态缓存**：曾按性能考虑加了 5 秒缓存，测试暴露出它会让"换号判定"滞后 5 秒
  （机器人刚登录后普通用户仍可能顶号），已移除。
- **补审计**：此前三个接口完全无痕迹。`/qrcode` 成功也记账（顶号起点），`-path`/`-image` 只记 FAIL 避免刷日志。
- 判据失败时 **fail-closed**（按"已登录"处理）：宁可让普通用户去找管理员，也不放行顶号。

**纠正严重性判断**：此前把「二维码对外」描述为「接管机器人账号」是高估——扫码只决定用哪个 QQ 登录 NapCat，
不泄露原登录号的密码与历史消息（历史数据仍按 `owner_qq=原号` 鉴权）。真实风险为
①顶号导致业务中断 ②未授权采集（影响面限于攻击者自己的群）③全程无审计。

### 4.3 限流 IP 可被 X-Forwarded-For 伪造绕过（编号 3，高）

**根因**：`AuthController.resolveClientIp` 与 `SubscriptionsController.getClientIp` 无条件取 XFF 首段当客户端 IP。
攻击者每请求换一个 XFF 值即可绕过「IP+用户名 5 次/分」的登录限流，也能伪造注册限流与审计 IP。

**修复**：新增 `common/ClientIpResolver`，规则：
- TCP 来源**不在** `app.security.trusted-proxies`（默认 `127.0.0.1,::1`，支持精确 IP 与 CIDR）→
  **完全忽略转发头**，用 `getRemoteAddr()`；
- 来源可信（确实在反代之后）→ 采信 XFF，且**从右往左取第一个非可信地址**（左侧条目是客户端可伪造的）；
- 只认 IP 字面量，非法值直接跳过，**不触发 DNS 解析**。

`application.yml` 新增 `app.security.trusted-proxies`（`TRUSTED_PROXIES` 环境变量可覆盖），`.env.example` 同步补文档。

### 4.4 登出后令牌 24 小时「复活」（编号 2，高）

**根因**：`TokenBlacklistService` 用固定 TTL `jwt.expiration`(24h)，而「记住我」令牌 30 天有效 →
登出 24 小时后黑名单条目自动过期，那枚令牌重新可用，等于没登出。

**修复**：改用 Caffeine `Expiry`、条目 value 存该令牌的过期时刻，**条目寿命对齐令牌自身的 `exp`**——
不早退（留漏洞）也不多留（白占内存）。`JwtUtil` 新增 `getExpirationFromToken()`；
`AuthController.logout` 把令牌自身过期时间传进去；拿不到有效期时走保守分支（按最长寿命保留）。

### 4.5 SSRF 可被 302 重定向绕过（编号 5，高）

**根因**：`MediaDownloadService.downloadFromUrl` 使用 `HttpURLConnection`，它**默认自动跟随重定向**，
而 `isBlockedUrl` 只校验首跳。给出一个「会 302 到 `http://127.0.0.1:9000/…` 的外部地址」，
即可把内网内容拉进本地媒体目录——而该目录由 `/images/**` 对外提供。

**修复**：`setInstanceFollowRedirects(false)` 改为**自己逐跳跟随**，**每一跳都重新过 SSRF 校验**，
相对 Location 用 `new URL(current, location)` 解析，跳数上限 3；响应体落盘逻辑抽成 `downloadBody(...)`。

测试为**差分设计**：被重定向到的"内网"目标**真的在监听并返回内容**（另有前置用例断言其可访问，
避免目标不可达导致假通过）。日志实证：

```
媒体下载跟随重定向(第 1 跳): http://127.0.0.1:53293/redir-to-blocked -> http://127.0.0.2:53294/secret
SSRF防护：拒绝访问内网/敏感地址(第 1 跳): http://127.0.0.2:53294/secret   ← 被拦
媒体下载跟随重定向(第 1 跳): .../redir-to-allowed -> http://127.0.0.1:53293/final  ← 正常跟随
```

### 4.6 `/api/astrbot/callback` 无归属校验 + 全文日志（编号 6，中）

先确认该端点**没有任何实际调用方**（仅 API 文档提及），但它会把回调内容写进消息库。修复：
- 群消息补 `hasGroupAccess` 校验（管理员豁免，口径与 `/analyze` 一致）——否则任何登录用户可往别人的群塞假消息；
- 日志改为只记 `length`，全文日志移到 `app.debug.log-media-payload` 开关后（与 `RootWebhookController` 同口径）。

### 4.7 上传类型白名单（死配置）+ MIME 可伪装（编号 7，中）

**根因**：`file.upload.allowed-types` 在代码里**从未被读取**；`/api/messages/upload` 与 `send-with-file`
只校验逻辑 fileType + 体积，扩展名与 Content-Type 全由客户端提供 → `.html` / `.svg` / `.exe` / 无扩展名文件都能落库分发。

**修复**：新增 `common/UploadTypePolicy`（通配 `image/*` 展开为具体扩展名、`.pdf` 单扩展名、留空 = 不限制），
`FileStorageService.uploadFile/uploadBytes` 接入校验。关键一点：**Content-Type 一律由扩展名推导，不采信客户端声明的 MIME**
——否则可把 `.html` 声明成 `image/png` 存进去形成 MIME 欺骗。未收录扩展名统一给 `application/octet-stream`。

### 4.8 清理媒体时每个文件一次全表 LIKE 扫描（编号 8，中）

**根因**：`FilePurgeService.softDeleteMessagesReferencingFile` 对每个被删文件执行 `content LIKE '%path%'` 全表扫描
→ 批量清理 N 个文件 = N 次全表扫描。

**修复**：从路径 `<mediaType>/<groupId>/<date>/<file>` 解析群号，改用带群号的查询，
**利用 `idx_group_time` 的群号前缀**把范围收窄到单个群；形态不符（旧版平铺文件/头像/其它中间产物）
返回 null 并**回退到原查询，保证不漏删**。

### 4.9 整群消息全量加载（编号 9，中）

先查实际调用情况：前端只用 `/group/{id}/paged` 与 `/since`，**非分页的 `/group/{id}` 根本没人调用**，
但可被外部打爆内存。三处改造：

| 位置 | 处理 |
|---|---|
| `/api/messages/group/{id}` | 有界，默认 200、上限 500，新增 `limit` 参数；保持原有过滤口径 |
| `/api/astrbot/analyze` | **`messageCount` 此前声明了却没用**，现真正生效并夹到 [1, 200]（前端默认就传 50，无行为回归）|
| `GroupTypeRecognitionService` | 有界取样，**顺带修掉反向 bug**：原查询是"新→旧"，却用 `subList(size-N, size)` 取尾部 = 取到**最旧**的 N 条，与注释"取最近消息样本"相反 |

**追加发现并修复**：UI 真正走的 `/api/astrbot/analyze-selected` 是 **N+1**——for 循环逐个 `getMessageById`，
选中 100 条就是 100 次往返，且 `messageIds` 无数量上限。改为一次 `IN` 查询（按入参顺序重排，保持原输出顺序与
逐条归属校验语义）+ 2000 条上限。

### 4.10 HTTP 客户端无超时（性能）

`HttpClientConfig` 重写为三个客户端，超时均可用 `app.http.*` / `HTTP_*_TIMEOUT_MS` 覆盖：

| 客户端 | 用途 | 超时 |
|---|---|---|
| `httpClient`（`@Primary`） | NapCat 等轻量调用 | 连接 10s / 读取 60s |
| `restTemplate` | AstrBot 大模型 | 连接 10s / 读取 5min |
| `longRunningHttpClient` | GPT-SoVITS 合成 | 连接 10s / 读取 5min |

替换掉全部 `new RestTemplate()`（4 处）与 `HttpClients.createDefault()`（2 处）。
`GptSovitsService` 中那个 `httpClient.close()` 必须删掉——它是共享 bean，关掉会毁掉整个连接池。

### 4.11 JWT 过滤器每请求 1 次 DB 查询 + 6 次签名校验（性能）

- **一次解析**：新增 `JwtUtil.parseTokenSafely()` 返回 `Claims`，`JwtAuthenticationFilter` 与
  `JwtHandshakeInterceptor`（WebSocket 握手，原来 4 次）都改为「一次解析 + 从 Claims 取 `jti/uid/tv/sub/role`」。
- **轻量查询**：`UserRepository` 新增 `AuthSnapshot` 投影（只查 `active` + `tokenVersion`），
  用 `findAuthSnapshotById` 替代 `findById`（不再加载整个实体、不进持久化上下文）。

### 4.12 验证码服务：内存不回收 + 缺账号级限额（编号 10，中）

**根因**：三个 `ConcurrentHashMap` 只靠"恰好读到空"清理，键随 QQ 数无限增长；限额只有「单 QQ 每天 10 次」，
**没有账号维度** → 登录用户可拿机器人给任意 QQ 发私信，是现成的骚扰通道。

**修复**：三个容器改 Caffeine（容量上限 + 自动过期）；新增**账号级每日限额**（10 次/账号/天）；
发送结果从 `boolean` 改为 `SendResult{SENT, RATE_LIMITED, SEND_FAILED}`，调用方按 429 / 500 分别提示。

### 4.13 前端 `DocView` 的 `v-html` 未消毒（编号 11，低）

`markdown-it` 开了 `html: true`，而 `v-html="renderedHtml"` 直接渲染 `md.render` 结果 →
文档正文里的 `<script>` / `onerror` 会原样进页面。已加 DOMPurify，白名单与 `RichTextRenderer` 对齐。

### 4.14 环境故障：前端启动器报「系统找不到指定的路径」（退出码 3）

**根因不在项目里，在 ServBay 的 npm 代理脚本。** `D:\ServBay\bin\npm.cmd` 第 51 行转发到
`%~dp0..\packages\node\%NODE_EXEC_VERSION%\npm.cmd`，默认 `NODE_EXEC_VERSION=current`，
但 `D:\ServBay\packages\node\` 下**只有 `23` 目录、没有 `current`**，也无任何 `.servbay.config` 覆盖版本
→ 转发目标不存在 → cmd 报「系统找不到指定的路径」（Win 错误码 3）。
用 `D:\ServBay\bin\npm.cmd -v` 可稳定复现该报错，输出与启动器报错完全一致。

**修复**（已在环境上执行并验证）：

```powershell
New-Item -ItemType Junction -Path "D:\ServBay\packages\node\current" -Target "D:\ServBay\packages\node\23"
```

撤销方式：`Remove-Item "D:\ServBay\packages\node\current" -Force`（只删联接，不影响 `23` 目录），
或在 ServBay 面板重新选择 Node 版本让它自行重建。

**两个连带发现**：
1. **退出码 3 是巧合、易误判**：`start-frontend.ps1` 自定义的退出码 3 表示"端口已被占用"，
   而这次的 3 来自 npm 失败——容易误判为端口冲突。
2. **启动器未识别该错误的原因**：`_common.ps1` 的 `Resolve-QqaiNpmCmd` 只做 `Test-Path`
   判断文件存在、**不验证 npm 能否真的运行**，所以把坏掉的 shim 当成了可用候选。

---

## 5. 验证结果汇总

新增 **14 个测试类、共 80 个用例**，全部通过；各组回归测试全绿。

### 5.1 新增测试

| 测试类 | 用例数 | 覆盖内容 |
|---|---|---|
| `MediaAccessControlTest` | 10 | 匿名 401、非群主 403、TTS 归属、中间产物仅 ADMIN、头像公开、路径穿越 400 |
| `NapCatQrAccessControlTest` | 4 | 未登录普通用户放行、已登录普通用户 403、管理员放行、限流 429 |
| `ClientIpResolverTest` | 11 | 伪造头无效、可信反代采信、链上取最右非可信、CIDR、IPv6、非法值 |
| `TokenBlacklistServiceTest` | 6 | 30 天条目不被 24h 截断、TTL 取自令牌 exp、保守兜底、登出链路 |
| `JwtAuthenticationFilterTest` | 7 | 无凭据 / 坏令牌 / 有效 / tv 不一致 / 已被禁用 / 用户已删 / 黑名单 |
| `MessageFetchBoundTest` | 7 | 取最近 N 条而非最旧、上下界夹取、排除已删除、批量取数、按群收窄 |
| `AstrBotAnalyzeMessageCountTest` | 3 | `messageCount` 解析与边界收敛 |
| `HttpClientTimeoutConfigTest` | 4 | **行为级**：三类客户端在超时内失败、快接口仍成功 |
| `MediaDownloadRedirectTest` | 4 | 逐跳校验、跳向内网被拒且不落盘、跳向白名单正常跟随、成环超限 |
| `AstrBotCallbackAccessControlTest` | 4 | 自己的群放行 / 别人的群 403 / 管理员豁免 / 无群号私聊不报错 |
| `FilePurgeServiceTest` | 4 | 媒体路径解析为群号、异常形态回退 |
| `UploadTypePolicyTest` | 7 | 通配展开、单扩展名、留空不限制、MIME 推导 |
| `UploadTypeWhitelistTest` | 3 | 端点级：`.html`→400、无扩展名→400、白名单内放行 |
| `QqVerificationServiceTest` | 6 | 正常发送、失败不产生验证码、账号级限额、单 QQ 限额、重放、爆破作废 |

### 5.2 回归测试（全部通过）

| 轮次 | 覆盖 | 结果 |
|---|---|---|
| 媒体鉴权 | `SecurityHardeningTest`、`ErrorLeakGuardTest`、`MediaDownloadTest`、`MediaRetentionTest`、`ActuatorHealthSecurityTest`、`ApplicationYamlStructureTest` | 33/33 |
| 二维码 | `SecurityHardeningTest`、`NapCatQrAccessControlTest`、`MediaAccessControlTest`、`AdminInputValidationTest` 等 | 34/34 |
| 限流 IP + 令牌黑名单 | `ApplicationYamlStructureTest`、`OrderOwnershipTest`、`CreditControllerIntegrationTest`、`RateLimiterServiceTest` 等 | 54/54 |
| 性能三项 | `JwtAuthenticationFilterTest`、`MessageFetchBoundTest`、`HttpClientTimeoutConfigTest` 等 | 58/58 + 17/17 |
| SSRF / 回调 / 清理 | `MediaDownloadTest`、`GroupDigestServiceTest`、`UserDeletionCascadeTest` 等 9 类 | 70/70 |
| 上传 / 验证码 / 前端消毒 | `UploadTypeWhitelistTest`、`QqVerificationServiceTest`、`SecurityHardeningTest` 等 5 类 | 59/59 |
| 前端构建 | `npm run build` | ✅ 成功 |

> 说明：全量 `mvn test` 单次运行超过 10 分钟被中断（**未跑完，非失败**）；上述分组已覆盖全部改动路径。
> 如需完整跑一遍建议放后台执行。

### 5.3 排查过程中踩到的坑（记录备查）

1. **测试配置覆盖主配置**：`src/test/resources/application.yml` 会覆盖主配置，且原本没有
   `file.upload.allowed-types` → 策略未启用，请求一路跑到 MinIO 才失败，表现为 500 而非 400。
   已把该配置补进测试配置。
2. **`users.username` 是 `VARCHAR(20)`**：测试用户名过长会插入失败。
3. **HTTP 桩服务线程池**：`HttpClientTimeoutConfigTest` 的桩服务最初用固定 2 线程，
   慢用例占满后 `/fast` 被排队而超时（非产品缺陷），改 `newCachedThreadPool()` 后正常。
4. **`OncePerRequestFilter` 提供的是 `logger` 而非 `log`**。

---

## 6. 未改动的遗留项与建议

以下项本轮**有意未动**，附判断供决策：

| 项 | 判断 |
|---|---|
| `ddl-auto: update` + Flyway 空跑 | **建议单独立项**。需先把现有表结构补成基线迁移脚本，再把 `ddl-auto` 降为 `validate`，不适合顺手改 |
| `LogController` 全量读日志 / `disk-usage` 递归统计 | 管理员接口、调用频率低，优先级低 |
| CSRF / SameSite、WebSocket `*` origin、`?token=` 兼容路径 | 已被 `SameSite=Lax` 兜底，属加固而非漏洞 |
| 注册竞态 | 收益低、改动面大 |
| `.env` 明文密钥 / MinIO 弱口令（`admin/password123`）/ JWT secret 含 `#`、`&` | **部署配置问题，改代码解决不了**，建议直接改 `.env` 与 MinIO 口令 |
| WebSocket 单机内存态、限流器进程内存态 | 仅横向扩容时才需处理 |

**启动器可加固项**（未改）：`Resolve-QqaiNpmCmd` 增加一次 `npm -v` 探测以剔除坏候选并给出明确提示；
`start-frontend.ps1` 区分"npm 启动失败"与"端口被占用"的退出码。

---

## 7. 需要人工执行的动作

1. **重启后端**（必须）：8081 上的进程启动于本轮全部改动之前，当前运行的是旧字节码。
   按项目约定 `mvn compile` 后重启即可生效，**不需要** `package`。
2. **生产环境配置**：
   - 若部署在 nginx / 网关之后，把网关地址（如 `172.17.0.0/16`）加进 `TRUSTED_PROXIES`，
     否则限流会按网关 IP 统计（不会漏限流，但会把所有人算作同一来源）。
   - 生产 HTTPS 部署必须设 `APP_COOKIE_SECURE=true`。
3. **验证二维码守卫的判据可靠性**：守卫的唯一判据是 `NapCatService.checkLoginStatus()`，
   它的所有失败路径都 `return false`（不抛异常）。请留意审计日志——若 QQ 明明在线却出现
   「获取登录二维码（机器人未登录）」，说明判据失效，需换更强信号（例如结合 NapCat 配置目录下
   `napcat_<qq>.json` 做双判据）。
4. **提交改动**：当前 32 个文件改动均未提交，建议按安全 / 性能 / 上传与验证码 拆成若干 commit。

---

## 8. 附录：文件清单

### 8.1 新增主代码（3）

| 文件 | 作用 |
|---|---|
| `common/ClientIpResolver.java` | 可信反代感知的客户端 IP 解析 |
| `common/UploadTypePolicy.java` | 上传类型白名单与 MIME 推导 |
| `config/MediaAccessFilter.java` | 媒体对象级授权过滤器 |

### 8.2 修改的已跟踪文件（29）

```
.env.example
backend/src/main/java/com/qqai/config/GlobalExceptionHandler.java
backend/src/main/java/com/qqai/config/HttpClientConfig.java
backend/src/main/java/com/qqai/config/JwtHandshakeInterceptor.java
backend/src/main/java/com/qqai/config/SecurityConfig.java
backend/src/main/java/com/qqai/controller/AstrBotController.java
backend/src/main/java/com/qqai/controller/AuthController.java
backend/src/main/java/com/qqai/controller/MessageController.java
backend/src/main/java/com/qqai/controller/PersonaController.java
backend/src/main/java/com/qqai/controller/SubscriptionsController.java
backend/src/main/java/com/qqai/controller/SystemController.java
backend/src/main/java/com/qqai/controller/UserProfileController.java
backend/src/main/java/com/qqai/repository/MessageRepository.java
backend/src/main/java/com/qqai/repository/UserRepository.java
backend/src/main/java/com/qqai/security/JwtAuthenticationFilter.java
backend/src/main/java/com/qqai/security/JwtUtil.java
backend/src/main/java/com/qqai/security/TokenBlacklistService.java
backend/src/main/java/com/qqai/service/AstrBotPersonaService.java
backend/src/main/java/com/qqai/service/AstrBotService.java
backend/src/main/java/com/qqai/service/FilePurgeService.java
backend/src/main/java/com/qqai/service/FileStorageService.java
backend/src/main/java/com/qqai/service/GptSovitsService.java
backend/src/main/java/com/qqai/service/GroupTypeRecognitionService.java
backend/src/main/java/com/qqai/service/MediaDownloadService.java
backend/src/main/java/com/qqai/service/MessageService.java
backend/src/main/java/com/qqai/service/QqVerificationService.java
backend/src/main/resources/application.yml
backend/src/test/resources/application.yml
frontend/src/views/DocView.vue
```

### 8.3 新增测试类（14）

```
backend/src/test/java/com/qqai/common/UploadTypePolicyTest.java
backend/src/test/java/com/qqai/controller/AstrBotAnalyzeMessageCountTest.java
backend/src/test/java/com/qqai/service/FilePurgeServiceTest.java
backend/src/test/java/com/qqai/service/QqVerificationServiceTest.java
backend/src/test/java/com/qqai/AstrBotCallbackAccessControlTest.java
backend/src/test/java/com/qqai/ClientIpResolverTest.java
backend/src/test/java/com/qqai/HttpClientTimeoutConfigTest.java
backend/src/test/java/com/qqai/JwtAuthenticationFilterTest.java
backend/src/test/java/com/qqai/MediaAccessControlTest.java
backend/src/test/java/com/qqai/MediaDownloadRedirectTest.java
backend/src/test/java/com/qqai/MessageFetchBoundTest.java
backend/src/test/java/com/qqai/NapCatQrAccessControlTest.java
backend/src/test/java/com/qqai/TokenBlacklistServiceTest.java
backend/src/test/java/com/qqai/UploadTypeWhitelistTest.java
```

### 8.4 新增配置项

| 配置 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| `app.security.trusted-proxies` | `TRUSTED_PROXIES` | `127.0.0.1,::1` | 可信反向代理地址（支持 CIDR），仅来源可信时才采信 XFF |
| `app.http.connect-timeout-ms` | `HTTP_CONNECT_TIMEOUT_MS` | 10000 | HTTP 客户端连接超时 |
| `app.http.response-timeout-ms` | `HTTP_RESPONSE_TIMEOUT_MS` | 60000 | 轻量内部调用（NapCat 等）读取超时 |
| `app.http.long-timeout-ms` | `HTTP_LONG_TIMEOUT_MS` | 300000 | 大模型 / 语音合成等长耗时调用读取超时 |
| `app.debug.log-media-payload` | — | `false` | 是否记录媒体回调 payload 全文 |
