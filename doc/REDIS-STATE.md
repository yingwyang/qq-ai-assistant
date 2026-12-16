# Redis 状态外置（2026-12-15）

本机已安装 Redis 7.4.8（`D:\Redis`，`127.0.0.1:6379`，无口令，RDB+AOF）。第一阶段把两类“多实例必须共享”的状态迁到 Redis，**Redis 不可用时自动回退进程内实现**，保持单实例可用。

## 1. 配置

`application.yml`：

```yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST:127.0.0.1}
      port: ${REDIS_PORT:6379}
      password: ${REDIS_PASSWORD:}
      timeout: 2s
      connect-timeout: 2s
app:
  redis:
    enabled: ${REDIS_ENABLED:true}
```

- `REDIS_ENABLED=false` 可整体关闭 Redis 路径（测试配置 `src/test/resources/application.yml` 已关闭）。
- Actuator 的 Redis 健康指示器在 `management.health.redis.enabled=false` 关闭：Redis 是可选共享层，故障时应用回退内存继续工作，不应让 `/actuator/health` 整体 DOWN。
- 依赖：`spring-boot-starter-data-redis`（Lettuce）。

## 2. 限流计数（RateLimiterService）

- key：`qqai:rl:<windowMinutes>:<key>`，例如 `qqai:rl:1:login:127.0.0.1:admin`
- 一条 Lua 脚本原子执行：`INCR key`，若计数为 1 则 `EXPIRE key windowSeconds`；返回计数 ≤ `maxRequests` 放行。
- 修复了旧“先 INCR 后 EXPIRE 中间崩溃留下永久 key”的风险。
- Redis 异常/返回空 → 记一次限流告警（同类告警每分钟最多一条），同一请求回退 Caffeine 固定窗口计数。

## 3. JWT 登出黑名单（TokenBlacklistService）

- key：`qqai:jwt:blacklist:<jti>`，value `1`，TTL = token 过期时刻 − 当前时间（严格对齐 `exp`，记住我 30 天不会被 24h 提前释放）。
- 登出：本地 Caffeine + `token_blacklist` 表 + Redis 三写；任一层失败不影响登出响应。
- 校验：先查本地缓存；未命中查 Redis（其他实例登出可见）；Redis 命中后写入本地缓存（按最长 token 寿命保守缓存）。
- 持久化兜底：DB 仍是事实来源；`@PostConstruct` 与每小时 `purgeExpired` 会把未过期条目同步回本地与 Redis（Redis 独立重启丢 key 时最多一小时内自愈）。
- 回退：Redis 关闭/故障时退化为原有的“本地缓存 + DB 启动恢复”，单实例行为不变，多实例不保证实时一致。

### 3.1 官方被动回复 msg_seq（OfficialReplySequencer）

- key：`qqai:official:seq:<groupOpenid>:<sourceMessageId>`；Lua 原子 `INCR` + `EXPIRE 3600`（每次取号刷新 1 小时过期，对齐旧实现“1 小时未使用可清理”）。
- 同一 source message 从 1 递增，最多 5 次，第 6 次抛 `BizException(429)`；`sourceMessageId` 为空时返回 1 且不访问 Redis（主动消息不参与去重）。
- Redis 不可用/关闭时回退进程内计数（单实例语义与旧实现一致）；指标 `qqai.redis.command{component="official-seq",op="incr"}`、`qqai.redis.fallback{component="official-seq"}`。
- 测试：`OfficialReplySequencerTest` 8 个（原 4 个本地语义 + Redis 递增/超限/故障回退/空 source 跳过 Redis）；相关 `OfficialImAdapterTest` 11（2026-12-16 增补官方图片/文件媒体与窗口拒绝不消耗 seq）、`OfficialMessagingPolicyTest` 7、`OfficialBotGatewayPolicyTest` 4、`OfficialTtsServiceTest` 6、`OutboundMediaServiceTest` 3 均通过。
- 补充（2026-12-16）：`OfficialMessagingPolicy` 的被动窗口接收时间与主动滑窗配额是**进程内本地建模**（非 Redis 共享）；多实例部署时各实例分别计数，只作为提前拒绝的保守护栏，最终仍由官方频控/错误码裁决。
- 真实 Redis 集成测试（默认不跑）：`mvn "-Dqqai.redis.live=true" "-Dtest=OfficialReplySequencerRedisTest" test`（Windows PowerShell 需加引号；连 127.0.0.1:6379，测试键前后清理）。2026-12-15 实测 1/1 通过：Lua 递增后键值=2、TTL 约 3600s、第 6 次 429、超限后键值=6、结束后测试键已删除。

### 3.2 前端 WebSocket 广播（WebSocketBroadcastRelay）

- 问题：原 RabbitMQ `broadcast.queue` 是单个共享队列，多实例下每条广播只会被其中一个实例消费，其他实例上的浏览器收不到推送。
- 方案：启用 Redis 时 `MessageBroadcastService` 先调用 `WebSocketBroadcastRelay.tryPublish`：把 `{origin, groupId, payload}` 发到频道 `qqai:ws:broadcast`，并直接在本机 `broadcastToGroup` 投递一次（不依赖本机订阅回环）；订阅端收到后忽略同 origin，其他 origin 在本机投递，每条广播在本机恰好投递一次。
- 订阅生命周期：不随 Spring 上下文自动启动（否则 Redis 离线时 `start()` 抛异常会拖垮应用）；应用就绪后惰性启动，失败每 15 秒重试，成功后由 `RedisMessageListenerContainer` 自身负责断线重连。
- 回退：`app.redis.enabled=false` 或发布异常时 `tryPublish` 返回 false，继续走 RabbitMQ 旧路径。
- 验证：`WebSocketBroadcastRelayTest` 5 个（发布信封+本机单次投递、发布异常不本机投递且返回 false、他实例消息投递、同 origin 忽略、禁用不发布）；实测（2026-12-15）：Redis 在线启动后 `PUBSUB NUMSUB qqai:ws:broadcast` = 1；停 Redis 后启动后端健康检查 200（不阻塞），启动 Redis 5 秒内订阅自动建立；运行中重启 Redis 5 秒内自动重订阅。

## 4. 验证记录

单元测试（测试 profile `app.redis.enabled=false`，不依赖本机 Redis）：
- `RateLimiterServiceTest` 6 个：内存窗口/并发/参数校验 + Redis 计数决定放行 + Redis 异常回退内存。
- `TokenBlacklistServiceTest` 7 个：DB 写入/失败兜底/启动恢复 + Redis 写入 TTL + 跨实例 Redis 命中 + Redis 故障回退本地。
- `JwtAuthenticationFilterTest` 7 个保持通过。

本机真实 Redis 实测（2026-12-15，后端 8081 新包）：
1. Redis 在线启动，健康检查 200。
2. 错误口令登录 6 次：`401,401,401,401,401,429`；Redis 出现 `qqai:rl:1:login:127.0.0.1:redis-smoke-*`，`GET=6`、`TTL=60`。
3. 管理员 token 登出：`/api/auth/logout` 200，同一 token 调 `/api/auth/me` 返回 401；Redis 出现 `qqai:jwt:blacklist:<jti>`，`TTL=21599`（token 6 小时有效）。
4. 停掉 Redis：登录仍返回 `401,401`（非 500），日志 `RateLimiterService - Redis 限流失败，回退内存计数: Redis command timed out`；重启 Redis 后 `PONG`，黑名单 key 由 AOF 恢复 5 条。
5. 双实例实测（A=8081，B=8082，B 关闭 RabbitMQ 监听）：错误口令登录 3 次 A + 3 次 B → `401,401,401,401,401,429`（第 6 次在 B 被拒），Redis 计数 6、TTL 60；在 A 实例登出后，同一 token 调 A、B 的 `/api/auth/me` 均返回 401（B 无本地缓存，经 Redis 命中黑名单）。

## 5. 运维

- 健康检查：`healthcheck.ps1` 新增 `redis` 项（`redis-cli ping`，支持 `-RedisHost/-RedisPort/-RedisCli`，口令读 `.env` 的 `REDIS_PASSWORD`）；不在线记 WARN、退出码不变（回退内存仍可用）。
- 备份：`backup-redis.ps1` 用 `redis-cli --rdb` 导出到 `backups/redis/dump-*.rdb`，校验 `REDIS` 魔数、记录 SHA-256、保留 14 天；每日 04:10 计划任务 `qqai-redis-backup`。
- 已验证：备份 RDB 在临时 6380 实例加载成功（6 个 key 与源一致）；任务 `LastTaskResult=0`；健康检查 Redis 在线 OK / 离线 WARN 且退出码 0。

## 6. 指标（Micrometer / Prometheus）

- `qqai_redis_command_seconds{component="rate-limiter"|"jwt-blacklist", op="incr"|"read"|"write"}`：Redis 调用耗时 Timer（含 `_count`/`_sum`/`_max`）。
- `qqai_redis_fallback_total{component="rate-limiter"|"jwt-blacklist"}`：Redis 失败/返回空而回退内存的次数 Counter；告警可基于 `rate(qqai_redis_fallback_total[5m]) > 0`。
- 实测（2026-12-15，`/actuator/prometheus` 管理员 Cookie）：正常路径出现 `qqai_redis_command_seconds_count{component="rate-limiter",op="incr"} 1`、`{component="jwt-blacklist",op="write"}` 等；停掉 Redis 后触发 2 次登录 + 1 次 `/api/auth/me`，重启后 `qqai_redis_fallback_total{component="rate-limiter"} 2`、`{component="jwt-blacklist"} 2`。
- 单测：`SimpleMeterRegistry` 断言正常路径只有 Timer、失败路径 Timer + fallback Counter 各 +1。

## 7. 尚未外置（后续阶段）

- WebSocket 连接表仍留在各实例（浏览器连接本身是本地会话；消息推送已通过 Redis Pub/Sub 跨实例）、TTS 串行队列与角色池、插件运行状态、事件去重表、部分 Caffeine 缓存。
- 本机 Redis 无口令仅监听回环；部署到其他主机前需加 `requirepass` 并配置 `REDIS_PASSWORD`。
- 多实例强一致依赖 Redis 可用；Redis 故障期间回退为单实例语义。
