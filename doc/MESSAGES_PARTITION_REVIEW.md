# messages 按月分区方案评审（2026-12-07）

> 结论先行：**现在不做分区**。三个硬阻断全部在临时库实测复现（全文索引与分区互斥、分区列类型不允许、唯一键必须含分区列），读路径也拿不到剪枝收益；冷热分离已经把热表基数问题解决掉。本文给出可复现的否决依据与验证数据，供评审存档。

## 1. 现场数据（实测，非估算）

| 项 | 实测值 | 来源 |
| --- | --- | --- |
| MySQL | 9.5.0 | `SELECT VERSION()` |
| `messages` 行数 | 20 706 | `SELECT COUNT(*)` |
| `messages` 数据 | 5.5 MB | `information_schema.tables.data_length` |
| `messages` 索引 | 10.8 MB | `information_schema.tables.index_length` |
| `send_time` 列类型 | `timestamp NOT NULL` | `information_schema.columns` |
| `content` 全文索引 | `ft_messages_content (content)` | `SHOW INDEX FROM messages` |
| 数据时间跨度 | 2026-12-05 22:22 ~ 12-07 01:23（3 天） | `MIN/MAX(send_time)` |
| `messages_archive` | 0 行 / 0.2 MB | 演练完已回搬 |
| `sql_mode` | `ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,...`（严格） | `SELECT @@sql_mode` |

关键观察：**索引比数据还大**（10.8 MB vs 5.5 MB）。11 个二级索引 + 主键 + 唯一键覆盖了 `group_id/server_recv_ms/send_time/archived/file_id/user_qq` 等几乎所有过滤维度，这是「按群 + 游标」读模型的产物。分区不会让这些索引变小，反而每个分区各维护一份索引树。

## 2. 否决依据

### 2.1 阻断一：InnoDB 分区表不支持 FULLTEXT 索引（实测 ERROR 1214）

在临时库按「复制结构 → 改键 → 分区」的常规路径执行时，`ALTER TABLE ... PARTITION BY` 直接失败：

```
ERROR 1214 (HY000): The used table type doesn't support FULLTEXT indexes
```

`messages` 上有 `ft_messages_content (content)`，消息搜索依赖它。要分区就必须先 `DROP INDEX ft_messages_content`，等于**全文搜索功能下线**——这不是性能取舍，是功能删除。

### 2.2 阻断二：`send_time` 是 TIMESTAMP，不能做分区列（实测 ERROR 1659）

砍掉全文索引后继续，按 `send_time` 分区仍然失败：

```
ERROR 1659 (HY000): Field 'send_time' is of a not allowed type for this type of partitioning
```

实测列类型是 `timestamp`。TIMESTAMP 受时区影响，MySQL 不允许它进入分区表达式。要分区必须先 `MODIFY send_time datetime`，连带改实体映射、时区处理和历史数据语义——**这是改数据模型，不是加索引**。

### 2.3 阻断三：所有唯一键必须包含分区列

`SHOW INDEX FROM messages`：

- `PRIMARY (id)`，`id bigint AUTO_INCREMENT`；
- `uk_group_msgid (group_id, message_id)`，唯一，**幂等入库的唯一保护**（同群同消息重复推送只落一行）。

分区表的每个 `UNIQUE`/`PRIMARY KEY` 都必须含分区列，于是被迫改成：

- `PRIMARY KEY (id, send_time)`；
- `UNIQUE KEY uk_group_msgid (group_id, message_id, send_time)`。

后者直接破坏幂等语义：同一条消息若因补采/重推导致 `send_time` 有毫秒差异，唯一键就拦不住，重复行进库。这是业务不变量的变更。

### 2.4 读路径不按 `send_time` 过滤，剪枝拿不到（实测分区列表）

`MessageRepository.findBeforeCursor`（对应索引 `idx_group_server_time`）：

```sql
SELECT * FROM messages
WHERE group_id = ? AND archived = 0 AND deleted = 0
  AND (server_recv_ms < ? OR (server_recv_ms = ? AND id < ?))
ORDER BY server_recv_ms DESC, id DESC
LIMIT ?
```

过滤列是 `group_id + server_recv_ms`，**没有 `send_time`**。在探针表（按天分区，数据 3 天）上实测 `EXPLAIN FORMAT=JSON` 的 `partitions`：

| 查询 | 命中分区 | query_cost |
| --- | --- | --- |
| 真实分页 SQL（无 `send_time`） | `p20261205, p20261206, p20261207, pmax`（全部） | 624.85 |
| 同 SQL + `send_time >= '2026-12-06'` | `p20261206, p20261207, pmax` | 604.35 |

即：真实读路径**不剪枝**，只有人工补上时间范围才剪枝。同理 `countActiveMessagesByGroupId`（无时间条件）、`countUnreadMessagesSince`（`server_recv_ms`）、`findRecentGroups`（按群聚合）都无法剪枝。

### 2.5 实测耗时：分区没有变快

同一查询在分区探针表与原表上的 `EXPLAIN ANALYZE` 实际耗时：

| 场景 | 分区表 | 原表（非分区） |
| --- | --- | --- |
| 游标分页 30 条（无 `send_time`） | 0.292 ms | 0.183 ms |
| 游标分页 30 条（补 `send_time` 范围） | 0.270 ms | — |
| 按群 `COUNT(*)`（3 256 行） | 7.82 ms | 8.01 ms |

2 万行量级下，分区带来的是**每分区索引扫描 + 归并的固定开销**（分页慢 60%），计数持平。收益要千万行级才可能出现。

## 3. 已解决的问题不需要分区再解一遍

冷热分离（`MessageColdArchiveService` + `messages_archive`）已经把热表基数从无界变成「保留期内的活跃数据」，并且：

- 分页在冷热边界只多一次查询（实测边界页 24ms）；
- 归档/回搬都有接口（`POST /archive/cold`、`POST /archive/cold/restore`），可灰度启停；
- 不触碰任何唯一键与业务不变量。

对比：分区要改主键、改唯一键、砍全文索引、改列类型、改全部读路径 SQL，收益却与冷表高度重叠。

## 4. 如果将来必须分区：最小改造清单

前提：单表稳定超过 5 000 万行，且 `send_time` 已成为所有主读路径的过滤条件。届时按顺序做：

1. **优先评估替代方案**：冷表 + 按年分表（`messages_2027`）> 原生分区 > 应用层分片。分表可保留原主键与唯一键，迁移风险最低，也不要求砍全文索引。
2. 若仍选原生分区（四项缺一不可）：
   - 把 `send_time` 从 `timestamp` 改成 `datetime`；
   - 删除 `ft_messages_content`，搜索改走外部索引（ES/Meilisearch）或冷表旁路；
   - 主键改 `(id, send_time)`、唯一键改 `(group_id, message_id, send_time)`，并接受幂等语义变化（或改「先查后插 + 分布式锁」）；
   - 读路径全部补 `send_time` 范围条件（游标改按 `send_time` 翻页），逐条 `EXPLAIN` 确认剪枝。
3. 演练：`doc/partition_probe.sql` 即本次实测脚本，可在从库/临时库重放；对比通过才动生产。
4. 回滚：原表改名 `messages_legacy`，分区表上线后双写校验 7 天，异常时 `RENAME TABLE` 回退。

## 5. 验证实验（本次已执行，30 分钟内可复现）

脚本：`doc/partition_probe.sql`（临时库 `qq_part_probe`，跑完即删，不碰生产）。执行顺序与实测结果：

```text
1) CREATE TABLE qq_part_probe.messages LIKE qq_chat.messages;      -- 结构复制
2) ALTER ... DROP INDEX ft_messages_content;                        -- 必须，否则 ERROR 1214
3) ALTER ... MODIFY send_time datetime NOT NULL;                    -- 必须，否则 ERROR 1659
4) ALTER ... DROP PRIMARY KEY, ADD PRIMARY KEY (id, send_time),
             DROP INDEX uk_group_msgid,
             ADD UNIQUE KEY uk_group_msgid (group_id, message_id, send_time);
5) ALTER ... PARTITION BY RANGE COLUMNS (send_time) (...4 个按天分区...);
6) INSERT INTO ... SELECT * FROM qq_chat.messages;                  -- 20 706 行
```

分区分布（`SELECT partition_name, table_rows FROM information_schema.partitions`）：

| 分区 | 行数 |
| --- | --- |
| p20261205 | 644 |
| p20261206 | 13 482 |
| p20261207 | 6 580 |
| pmax | 0 |

结论：三处结构改造全部"成功"，但代价是全文搜索下线 + 数据模型变更；而读路径的剪枝与耗时数据（§2.4、§2.5）说明改造换不来收益。

## 6. 评审结论

| 方案 | 改动面 | 收益 | 风险 | 结论 |
| --- | --- | --- | --- | --- |
| 维持冷热分离 | 已上线 | 热表有界、分页/统计可控 | 低 | **采纳** |
| 按月原生分区 | 主键+唯一键+列类型+全文索引+全部读路径 | 仅统计类查询剪枝 | 幂等语义破坏、全文搜索下线、读放大 | 否决（当前） |
| 按年分表 | 迁移+路由 | 与冷表重叠，但可保留索引与键 | 中 | 备选（>5 000 万行时再评） |

触发重新评审的条件（写死，避免拍脑袋）：`messages` 单表 > 5 000 万行，且 `findBeforeCursor` P95 > 300ms，且加索引/冷表仍无法收敛。
