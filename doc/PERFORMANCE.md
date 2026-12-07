# 性能与复杂度优化（初步，2026-12-05）

> 目标：把三条热路径的复杂度从上界不明的退化形态，收敛到可证明的 O(log N + k)。
> 范围：keyset 分页、WebSocket 广播倒排、关键词搜索时间窗、FULLTEXT、去 COUNT、媒体哈希去重、归档表冷热分离。

## 1. 改动明细

### 1.1 keyset 分页（深翻页不再线性）

- 端点：`GET /api/messages/group/{groupId}/before?beforeRecvMs=&beforeId=&size=&selfQq=`
- 游标：当前最旧一条的 `(serverRecvMs, id)`；查询条件
  `serverRecvMs < ? OR (serverRecvMs = ? AND id < ?)`
- 实现：`MessageRepository.findBeforeCursor` + `MessageService.getMessagesBefore`（多取 1 条判断 `hasMore`）
- 前端：`ChatInterface.loadMoreMessages` 改传游标，不再累加 `page`

复杂度：OFFSET 分页是 O(offset + k)，keyset 恒为 O(log N + k)。

### 1.2 WebSocket 广播倒排

- 新增 `groupSessions: groupId → sessionIds`，订阅/退订/断连同步维护
- `broadcastToGroup` 只遍历「该群订阅者 + 全局订阅者」，不再遍历全部在线会话
- 复杂度：O(在线会话数) → O(该群订阅数 + 全局订阅数)

### 1.3 搜索时间窗回退

- `MessageService.searchMessages` 先扫最近 **30 天**，命中不足再全量回退
- `runSearch(...)` 抽出可复用 Specification；窗口条件 `serverRecvMs >= now-30d`
- 前置通配 `LIKE '%kw%'` 仍无法走索引，但扫描范围从「全历史」缩到「最近 30 天」

### 1.4 索引核查结论

原计划补 `(group_id, server_recv_ms, id)` 复合索引，实测**不需要**：

- InnoDB 二级索引叶子节点自带主键，反向扫描 `(group_id, server_recv_ms)` 时同毫秒内 id 天然倒序
- `EXPLAIN ANALYZE` 显示无 `Sort` 节点，优化器仍选 `idx_group_server_time`
- 已回退该索引（entity / init SQL / 本地库均未保留），避免无谓写放大

### 1.5 FULLTEXT(ngram) 搜索

- 启动时 `FullTextSearchSupport` 检查 `messages.ft_messages_content`，缺失则按配置 `search.fulltext.auto-create=true` 创建 `FULLTEXT ... WITH PARSER ngram`
- 关键词、无标签时优先 `MATCH(content) AGAINST(? IN BOOLEAN MODE)`（短语匹配，去掉引号/反斜杠）
- 索引缺失 / 非 MySQL / SQL 异常 → 打日志并回退 LIKE，不影响功能
- `EXPLAIN` 已确认命中 `ft_messages_content`（Full-text index search）

### 1.6 列表 COUNT 移除

- `/paged` 默认 `withTotal=false`：多取 1 条判断 `hasMore`，不再执行 `COUNT(*)`
- 需要精确总数时显式传 `withTotal=true`
- 前端首屏与旧分页兜底都改用 `hasMore`

### 1.7 媒体按内容哈希去重

- 新表 `media_objects`（group_id + media_type + content_hash 唯一）
- 下载完成后计算 SHA-256；同群同类型同内容命中则删除新文件、复用旧路径
- 只在同群范围去重，避免跨群复用造成媒体 ACL 越权

### 1.8 归档表冷热分离（物理归档）

按月分区被唯一键挡住（见 §4），改用「热表 + 冷表」两段式：

- 冷表 `messages_archive` 由 `MessageColdArchiveService.init()` 用 `CREATE TABLE IF NOT EXISTS messages_archive LIKE messages` 建出，连同索引、唯一键、FULLTEXT 一起复制；非 MySQL / 建表失败则 `available=false`，功能自动降级。
- 搬迁：只搬**已逻辑归档**的行（`WHERE archived = 1 AND send_time < cutoff`，默认 1000/批，最多 200 批），同一事务内 `INSERT INTO messages_archive SELECT * ... WHERE id IN (...)` 后 `DELETE` 同批 id。失败最多产生重复行，不会丢消息；重复行靠冷表唯一键报错暴露，并由 `stats` 的 `duplicates` 计数点名。实测（2026-12-07）：同一时刻插两条对照行，`archived=0` 留在热表、`archived=1` 移入冷表（`moved=1`、`hot=20707`、`cold=1`），清理后 hot/cold 回到 20706/0。
- 读取：`MessageService.getMessagesBefore` 先查热表（多取 1 条判断是否够），不够且冷表可用时用 `findBeforeCursorArchive` 补位，合并后按 `(serverRecvMs, id)` 降序重排再截断。对前端完全透明，翻页游标不变。
- 调度与开关：`archive.cold.enabled`（默认 false）、`retention-days=180`、`batch-size=1000`、`max-batches=200`。**没有独立 cron**：2:00 逻辑归档标完 `archived=true` 后在同一任务里接力跑冷备；手动 `archiveOldMessages` 同样接力。开关关闭或冷表不可用时链为空操作。
- 管理端：`GET /api/messages/archive/cold/stats`（含 `hot/cold/duplicates`）、`POST /api/messages/archive/cold?days=&batchSize=&maxBatches=`、`POST /api/messages/archive/cold/restore?batchSize=&maxBatches=`（均 ADMIN），页面在「数据维护 → 冷热分离（物理归档）」。

与既有 `MessageArchiveService` 的关系：后者是**逻辑归档**（`archived=true` + 导出 JSON），只改可见性；冷表是**物理搬迁**，减少热表体积与深分页扫描面。两段串成一条链，冷备只搬已归档的行，不会越过逻辑归档把仍算在线的消息搬走。

### 1.9 侧边栏群列表预聚合快照（recent-groups 不再扫历史）

`GET /api/messages/recent-groups` 原来每个请求都要跑一次 `MessageRepository.recentGroupStats`：按群 `LEFT JOIN messages` 算 `MAX(server_recv_ms)` 和未读数，20.7k 条消息时单次 54–68ms、扫 4400+ 行/群。命中频率又很高（进首页、切群都刷），是全站最贵的读接口。

改成「后台定时算一次、请求只读快照」：

- `RecentGroupStatsService` 每 `messages.recent-groups.refresh-ms`（默认 5000ms）跑两条语句：`UPDATE chat_groups ... SET last_recv_ms = COALESCE(MAX(m.server_recv_ms),0)` 和 `REPLACE INTO group_list_stats SELECT ... COUNT(...) GROUP BY user_id, group_id`。实测两条合计 96–130ms，占空比约 2.5%（50 个有已读记录的群）。
- 读路径 `statsFor(userId, groupIds)` 变成一次 `LEFT JOIN` 点查：61 个群 1.1ms，不再碰 `messages`。
- 口径与原 SQL 逐列对齐：只算 `archived = 0 AND deleted = 0`；未读按 `server_recv_ms > CAST(UNIX_TIMESTAMP(last_read_time)*1000 AS SIGNED)`；没有 `group_read_state` 的群不进快照表，读侧 `COALESCE(s.unread_count,0)` 等价于原来 `CASE WHEN MAX(last_read_epoch) IS NULL THEN 0`。
- 表结构：启动时 `ensureSchema()` 查 `information_schema` 给 `chat_groups` 补 `last_recv_ms BIGINT NULL`，并 `CREATE TABLE IF NOT EXISTS group_list_stats(user_id, group_id, unread_count, refreshed_at, PRIMARY KEY(user_id, group_id))`。
- 降级：开关 `messages.recent-groups.snapshot-enabled=false`、建表失败或快照尚未就绪时 `statsFor` 返回 `null`，`MessageService` 回退原实时 SQL；单测里未注入服务时走同一条回退。刷新失败只记日志，保留上一份快照，不会把未读刷成 0。

代价：最后消息时间与未读数最多滞后一个刷新周期（默认 5 秒）。

### 1.10 删掉 `readTimeMap` 死查询（recent-groups）

`MessageService.getRecentGroupsForUser` 第 2 步原本按群批量查 `group_read_state` 填一个 `readTimeMap`，注释写「批量查用户对这些群聊的 lastReadTime」——但全文件只有声明和写入，**没有任何读取方**（未读已由 §1.9 的快照/原 SQL 在库里算好）。这段查完就丢，纯多一次往返。

删掉后同一接口的服务器计数从 `Com_select +11 / Questions +13` 降到 `+10 / +12`；回归测试 `MessageServiceRecentGroupsPinTest#recentGroupsDoesNotQueryReadStateTable` 用 `verify(readStateRepository, never())` 钉住，防止被顺手加回来。

### 1.11 群 ACL 拆出 `hasOwnerQqAccess`（同一请求不再查两遍官方绑定）

`paged` / `before` / `since` 先算 `officialAccess = officialBindingService.hasAccess(userId, groupId)`，再调 `securityHelper.hasGroupAccess(groupId, userQqList)`；而后者内部**又查了一次**同一个 `official_group_bindings`。官方绑定在一次请求内不可能变化，第二次纯属重复。

给 `SecurityHelper` 加 `hasOwnerQqAccess(groupId, userQqList)`（只查 `chat_groups` 的 owner_qq ACL），四处「已经算过 officialAccess」的调用点改用它；`hasGroupAccess` 保留给没预判官方权限的调用方，语义不变。`paged` 单请求服务器查询数 8 → 7，403 语义实测不变（不存在的群仍返回 403）。

### 1.12 recent-groups 的官方群合并只算一次（9 → 7 条语句）

`getRecentGroupsForUser(userId, ownerQqList, officialGroupIds)` 的 3 参重载犯了跟 §1.11 同一类错：先调 2 参重载（它内部结尾会 `applyPinsAndSort` → 查 `group_pins`），再单独查官方群、**再算一次** `recentGroupStats`、**再** `applyPinsAndSort` 一次。用 `general_log` 抓单请求语句，实际是 9 条业务 SELECT：`users` / `user_qq_bindings` / `official_group_bindings` / `chat_groups`(owner IN) / 快照统计 / `group_pins` / `chat_groups`(官方 IN) / 快照统计（第二遍）/ `group_pins`（第二遍）。

改成：两个来源各收集成行 → `owner∪official` 的 id 并集只调一次 `recentGroupStats`（快照优先，缺失才回退原 SQL）→ 只调一次 `applyPinsAndSort`；`applyPinsAndSort` 在 `rows` 为空时直接返回，空群列表不再查置顶。回归测试 `MessageServiceRecentGroupsMergeTest` 用 `verify(recentGroupStatsService, times(1))` / `verify(groupPinService, times(1))` 钉住「只算一次」，另有一条断言官方群只有在传入 `officialGroupIds` 时才进同一次统计。

同一份数据（uid2：62 个自有群 + 2 个官方群）上 `general_log` 数语句：**9 → 7**，响应语义不变（64 行、6 个置顶在前、非置顶按 `lastMessageTime` 降序、官方群 `official=true` 排在尾部、23 个群未读 >0）。

## 2. 实测

环境：本地 MySQL 8，群 `1121567934` 约 4 万条消息。

| 场景 | 耗时（3 次） |
|---|---|
| OFFSET 分页 `page=1000&size=50` | 0.207s / 0.185s / 0.189s |
| keyset 分页 `size=50` | 0.016s / 0.020s / 0.013s |

约 **12 倍** 差距，且 OFFSET 还附带一次 `COUNT(*)`。keyset 游标连续性已实测：第一页最旧 `(1796420956917, 269025)`，下一页返回 `269024/269022/269016`，无重叠。

接口样例：

```json
{"messages":[...5 条...],"total":null,"hasMore":true,"page":0,"size":5}
```

FULLTEXT 执行计划：

```text
-> Full-text index search on messages using ft_messages_content (content = '"qqai"')
```

### 2.1 群列表快照的 A/B（2026-12-08）

同一份 jar、同一份脚本 `python bench/baseline.py --runs 3 --sessions 20 --pages 4`（20 会话 × 6 请求，取 3 轮中位数），同一时段跑两次，唯一差别是 `--messages.recent-groups.snapshot-enabled=false`：

| 场景 | 改造前（实时聚合） | 改造后（快照） |
|---|---|---|
| 120 请求总耗时（中位） | **1.966s**（1.933–1.983） | **0.715s**（0.710–0.807） |
| `recent-groups` p50 / p95（并发） | 67.5ms / 83.6ms | 5.8ms / 7.6ms |
| `recent-groups` p50（串行 micro） | 58.6ms | 5.4ms |
| `paged` / `before` p50 | 5.3ms / 4.8ms | 5.6ms / 5.5ms（噪声内） |
| `Innodb_rows_read`（120 请求） | 460,579 | 10,603 |
| `Handler_read_next`（120 请求） | 450,733 | 760 |

两端区间不重叠：改造后最慢 0.807s 仍快于改造前最快 1.933s。两个翻页端点没有变化，说明收益全部来自 `recent-groups`。同一事务内逐群比对 61 个群的 `last_recv` 与 `unread`，与旧 SQL 差异均为 0。

代价是 5 秒滞后：截图/刷新时未读数与最后消息时间最多晚一个刷新周期；要更实时就把 `MESSAGES_RECENT_GROUPS_REFRESH_MS` 调小（刷新成本线性上升）。

### 2.2 第 2、3 条的每请求查询数（2026-12-08）

这两条省的是「同一请求里的重复/无用查询」，对 wall 时间影响在噪声内，所以用**服务器侧计数**验收（`SHOW GLOBAL STATUS LIKE 'Com_select'` 单请求前后差）：

| 端点 | 改前 | 改后 | 说明 |
|---|---|---|---|
| `GET /group/{id}/paged?page=0&size=50` | 8 | **7** | 去掉重复的官方绑定查询（§1.11） |
| `GET /recent-groups` | 11 | **10** | 去掉死查询 `readTimeMap`（§1.10）；按业务 SELECT 数 9 → 7，见 §2.3 |
| `GET /group/{id}/before` | 8 | 7 | 同 §1.11 |

整轮 120 请求的合计：`Com_select` 907 → **787**（-120），`Questions` 1439 → **1303**；`bench/baseline.py --runs 3 --sessions 20 --pages 4` 两次复测总耗时 0.799s / 0.785s（0.693–0.838），p50 与 §2.1 的改造后数字一致。

顺带反证一条：`/before` 偶尔量到 24+ 次 SELECT，曾疑似 `enrichReactions` N+1。用 `general_log` 抓单请求真实语句：只有 8 条（users / user_qq_bindings / official_group_bindings / chat_groups count / messages / 反应批量查询 + 事务控制语句），**没有逐条查询**；24 的读数来自并发客户端（前端轮询、QQ 侧入库）污染全局计数。`enrichReactions` 是批量 `findByMessageDbIdIn`，保持原样。

### 2.3 第 4 条（官方群合并）的 A/B（2026-12-08）

用 `general_log` 抓**单请求**真实语句（先 `TRUNCATE mysql.general_log`，再发一次请求，再关日志），同一份数据（uid2：62 个自有群 + 2 个官方群）跑 3 次，语句数稳定：

| 端点 | 旧代码 | 新代码 | 说明 |
|---|---|---|---|
| `GET /recent-groups` | 9 条业务 SELECT | **7** | 少一遍快照统计、少一遍 `group_pins`（§1.12） |

延迟不承诺收益：把新代码热身后 300 次 p50 是 10.92ms，旧代码同法 7.65ms；但同一时段**没改过的** `paged` 也从 7.74ms 漂到 11.26ms（-45%），说明这台机器上的 wall 噪声大于两条轻查询的差异（`p50` 比值：旧 recent-groups/paged = 0.99，新 = 0.97，相对成本没变）。所以这条的验收用语句数，不用耗时。

要复现这套计数：

```bash
# 1) 开日志到表
mysql -uroot -p qq_chat -e "SET GLOBAL log_output='TABLE'; TRUNCATE mysql.general_log; SET GLOBAL general_log=1"
# 2) 发一次请求
curl -s -o /dev/null -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8081/api/messages/recent-groups
# 3) 关日志并读语句（argument 是 binary 字符集，别套 REGEXP_REPLACE，会报 3995）
mysql -uroot -p qq_chat -e "SET GLOBAL general_log=0; SELECT thread_id, LEFT(argument,90) FROM mysql.general_log WHERE command_type='Query'"
```

## 3. 复杂度对照

| 路径 | 优化前 | 优化后 |
|---|---|---|
| 深分页 | O(offset + k) + COUNT | O(log N + k) |
| WS 广播 | O(全部在线会话) | O(群订阅数 + 全局订阅数) |
| 关键词搜索 | O(全历史 LIKE 扫描) | FULLTEXT 倒排 O(命中)；不可用才回退时间窗 LIKE |
| 列表计数 | 每次 COUNT(*) | 默认 `hasMore`，不跑 COUNT |
| 媒体重复 | 每次重复落盘 | 同群同哈希复用旧文件 |
| 热表体积 | 随历史线性增长 | 超保留期整行迁到 `messages_archive`，热表只留在役数据 |
| 单次响应空间 | O(k) | O(k)，k≤500 |
| 单请求 SQL 条数 | 8–11（含重复/无用查询） | 7–10，重复的官方绑定判定、死查询、官方群重复统计/置顶都已去掉 |

## 4. 仍未解决

- **TTS 串行**：GPT-SoVITS 权重是服务端全局态，吞吐恒为 1；需多实例（按音色分片）或每请求带权重，属架构级改造。
- **按月分区不做**：MySQL 要求分区表的所有唯一键包含分区列，现有 `uk_group_msgid(group_id, message_id)` 不含 `send_time`。已改用 §1.8 的归档表方案达到同样目的（控制热表体积），不再计划分区。
- **冷表读取是补位式**：只有热表不够一页时才查冷表，单页跨冷热边界会多一次查询；冷表本身没有额外索引优化（沿用 `LIKE messages` 的结构）。
- **FULLTEXT 的边界**：ngram 对单字/符号不友好，已保留 LIKE 回退；搜索结果排序按 `send_time`，不是相关度。
- **群列表快照是最终一致的**：未读与最后消息时间滞后一个刷新周期（默认 5s）。多实例部署时每个实例都会各自刷新同一张 `group_list_stats`，以最后写入为准；当前单实例没有问题，水平扩容前应改成由一个调度者刷新或加分布式锁。

## 5. 复现与验证

```bash
# 复杂度断言（单测）
mvn -o -B -ntp -Dtest=MessageServiceSearchWindowTest,FrontendMessageWebSocketBroadcastTest test

# 深分页对比
curl -H "Cookie: qqai_token=<JWT>" ".../paged?page=1000&size=50" -w '%{time_total}\n'
curl -H "Cookie: qqai_token=<JWT>" ".../before?beforeRecvMs=<ms>&beforeId=<id>&size=50" -w '%{time_total}\n'
```

群列表快照的 A/B（同 jar、同脚本，只切开关）：

```bash
# 开（默认）：recent-groups p50 ≈ 5.8ms，120 请求 ≈ 0.71s
python bench/baseline.py --runs 3 --sessions 20 --pages 4

# 关：走原来的实时聚合，recent-groups p50 ≈ 67.5ms，120 请求 ≈ 1.97s
java -jar backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar --messages.recent-groups.snapshot-enabled=false
python bench/baseline.py --runs 3 --sessions 20 --pages 4
```

单请求 SQL 条数（第 2、3 条用的是这个口径）：

```bash
mysql -uroot -p -N -B -e "SHOW GLOBAL STATUS LIKE 'Com_select'"   # 调用前
curl -s -o /dev/null -H "Authorization: Bearer <JWT>" "http://127.0.0.1:8081/api/messages/group/1121567934/paged?page=0&size=50"
mysql -uroot -p -N -B -e "SHOW GLOBAL STATUS LIKE 'Com_select'"   # 调用后，差值即该请求的 SELECT 数
```

计数是全局的，旁边有前端轮询/QQ 入库时会偏高；要单请求准确值就临时开 `general_log` 抓语句（见 §2.2 对 `enrichReactions` 的反证）。
