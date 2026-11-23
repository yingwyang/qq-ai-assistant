# 严重缺点与风险清单（2026-11-24）

> 面向答辩与后续迭代：只列**已核实**的问题，每条给出代码位置、影响、缓解建议与「答辩口径」。
> 规模基线：后端 229 个 Java 文件 / 约 4.1 万行；前端 45 个 Vue + 35 个 JS；后端测试 402 项全绿（2026-11-23）。

## 一、安全（P0）

### 1. 官方机器人 AppSecret 明文入库
- 位置：`entity/UserOfficialBot.java` 的 `appSecret` 字段；`service/UserOfficialBotService.java` 只在接口回显时 `mask()`。
- 影响：数据库、备份、慢查询日志任一泄露 = 机器人凭证泄露，可被冒用发消息。
- 缓解：AES-GCM + 外部密钥（环境变量/KMS）；启动时解密，落库加密；密钥轮换流程。
- 答辩口径：承认是已知短板，说明「掩码只解决回显，不解决静态存储」，并给出上述改造方案。

### 2. JWT 登出黑名单在进程内存
- 位置：`security/TokenBlacklistService.java`（Caffeine）。
- 影响：服务重启后已登出的 token 重新可用；多实例部署时各实例黑名单不一致。
- 缓解：Redis 或 `token_blacklist` 表 + 定期清理。

### 3. 限流器在进程内存
- 位置：`common/RateLimiterService.java`（Caffeine 固定窗口）。
- 影响：重启清零；多实例各自计数，登录/群发/官方 TTS 限流可被绕过。
- 缓解：Redis 计数器或网关层限流。

### 4. 注册无邮箱验证 / 无审核
- 位置：`controller/AuthController.java` 注册接口（仅 IP 限流）。
- 影响：可批量注册刷新人额度；无密码找回。
- 缓解：邮箱验证码 + 邀请码/审核开关 + 找回密码流程。

### 5. 单实例、无租户隔离
- 现状：`ADMIN/USER` 两角色；所有用户共享同一 MySQL、AstrBot、GPT-SoVITS。
- 影响：无法多客户隔离；一个客户的重负载会影响所有人。
- 缓解：共享 `tenant_id` 或每客户独立部署（历史方案见 `doc/ENTERPRISE_GRADE_PLAN.md`）。

## 二、数据与架构（P0）

### 6. Flyway 已启用但没有迁移脚本
- 证据：`application.yml` 中 `spring.flyway.enabled=true`、`locations=classpath:db/migration`，但该目录 **0 个文件**；实际 schema 由 `ddl-auto=update` 维护。
- 影响：生产库结构不可复现；列长度/唯一索引变更必须手工 `ALTER`（本项目已多次踩：`message_id` 255、`bot_id` 放宽、`uk_group_msgid`）。
- 缓解：把 `init-mysql.sql` 拆成 V1/V2… 迁移脚本，关闭 `ddl-auto`，启动即校验。

### 7. 关键状态都在单进程内存
- 清单：WS 会话表（`FrontendMessageWebSocketHandler`）、官方 `msg_seq`（`OfficialReplySequencer`）、组件状态（`target/test-components-state.json` / `ComponentStateStore`）、JWT 黑名单、限流计数。
- 影响：重启丢状态；无法水平扩展；官方多实例会重复 seq 触发 40054005。
- 缓解：Redis/DB 承载会话与计数；组件状态入库。

### 8. 官方网关没有 session resume
- 位置：`im/official/OfficialBotGateway.java` 只处理 `RESUMED` 事件，从未保存 `session_id`/`seq` 发起 resume；重连一律重新 Identify。
- 影响：断线期间的事件永久丢失（官方不补发历史）。
- 缓解：保存 `session_id + lastSeq`，重连先发 op=6 Resume，失败再 Identify。

## 三、可靠性与成本（P1）

### 9. 官方通道单点
- 单 active 机器人、单 WebSocket；`OfficialReplySequencer` 进程内。
- 影响：网关掉线期间收不到任何群消息；多实例需改计数存储。

### 10. AstrBot 是唯一 AI 通道
- 影响：AstrBot 挂掉时聊天/摘要/分析全不可用，无降级到直连模型。
- 缓解：`ChatProvider` 已有抽象，可加 OpenAI 兼容兜底实现。

### 11. TTS 全局串行
- 位置：`service/GptSovitsService.java` 的 `ttsLock`（单锁串行合成）。
- 影响：并发请求排队；长文本会阻塞其他人。
- 缓解：按角色分锁 / 队列 + 超时；或独立 TTS 服务。

### 12. 长驻进程靠人工托管
- 后端/Vite 由启动器或手工命令拉起；DSH 后台任务会随运行器退出（实测 exit 1073807364）。
- 缓解：Windows 服务 / NSSM / systemd；健康检查 + 自动重启。

### 13. 可观测性偏弱
- 只有日志 + `actuator health/info/metrics`；无 trace、无告警、无业务指标面板。
- 缓解：Micrometer + Prometheus + 关键链路埋点（收消息→入库→AI→回复）。

## 四、官方通道能力缺口（P1）

### 14. 网页不能向官方群发图片/文件
- 位置：`adapter/im/OfficialImAdapter.java` 对 `image/file` 段显式返回「暂不支持」。
- 现状：文本、@、回复、TTS 语音已支持。

### 15. 群名依赖「旧名替换」启发式
- 官方接口不会因机器人改名而更新群名；当前用 `previous_bot_name` 做子串替换。
- 风险：若群名里的旧名不是机器人名，会被误替换（概率低，仅限该机器人所在官方群）。

### 16. 被动回复窗口/主动频控未建模
- 官方要求被动回复带 `msg_id`，超过窗口或频控会失败；代码依赖官方报错，未提前判断。
- 缓解：记录事件时间，超过窗口直接走主动消息或拒绝并提示。

## 五、工程质量（P2）

### 17. 测试结构偏「单元/切片」
- 402 项全绿，但官方网关无集成测试（依赖真实凭证 + IP 白名单）；前端只有 `npm run guard`，无 e2e。
- 缓解：mock 官方 HTTP/WS 的契约测试；Playwright 关键路径回归。

### 18. 文档与代码漂移
- `doc/CODE_WIKI.md` 原本没有官方通道章节（本次补）；`doc/DEFENSE_GUIDE.md` 仍以 NapCat 为主线（本次加现状说明）。
- 缓解：文档随批次更新，关键类名/接口写进文档并由 `npm run guard` 类脚本校验。

### 19. 前端大组件
- `ChatInterface.vue` 约 3000 行，逻辑（加载/WS/发送/TTS/摘要）耦合。
- 缓解：拆 composable（`useChatMessages`/`useComposer`/`useGroupDigest`）。

### 20. 归档与保留策略存在但需按部署确认
- `MessageArchiveService`（每天 2:00 归档 90 天前）、`MediaRetentionScheduler`（每天 4:00）、订阅过期任务（2:00）均已实现。
- 风险：默认 cron 在生产是否需要调整、归档后查询是否覆盖历史，需在部署文档中明确。

## 六、答辩时的建议讲法

1. **主动承认边界**：单实例、无多租户、密钥未加密——这是「课程/毕业设计规模」与「生产级」的差距，不是没意识到。
2. **给出演进路径**：Redis 化状态 → Flyway 迁移 → 密钥加密 → 官方 resume → 多实例。
3. **强调已解决的难点**：官方协议适配（openid/引用/转发/TTS 两步上传/msg_seq）、媒体 ACL、计费归属可证、消息去重维度修正。
4. **用证据说话**：402 项测试、真实群联调日志、DB 回填结果、Playwright 截图。
