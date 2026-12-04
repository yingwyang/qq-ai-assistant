# 性能与复杂度优化（初步，2026-12-05）

> 目标：把三条热路径的复杂度从上界不明的退化形态，收敛到可证明的 O(log N + k)。
> 范围：keyset 分页、WebSocket 广播倒排、关键词搜索时间窗；不含 FULLTEXT/分区等大改。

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

## 3. 复杂度对照

| 路径 | 优化前 | 优化后 |
|---|---|---|
| 深分页 | O(offset + k) + COUNT | O(log N + k) |
| WS 广播 | O(全部在线会话) | O(群订阅数 + 全局订阅数) |
| 关键词搜索 | O(全历史 LIKE 扫描) | FULLTEXT 倒排 O(命中)；不可用才回退时间窗 LIKE |
| 列表计数 | 每次 COUNT(*) | 默认 `hasMore`，不跑 COUNT |
| 媒体重复 | 每次重复落盘 | 同群同哈希复用旧文件 |
| 单次响应空间 | O(k) | O(k)，k≤500 |

## 4. 仍未解决

- **TTS 串行**：GPT-SoVITS 权重是服务端全局态，吞吐恒为 1；需多实例（按音色分片）或每请求带权重，属架构级改造。
- **按月分区暂不可直接做**：MySQL 要求分区表的所有唯一键包含分区列，现有 `uk_group_msgid(group_id, message_id)` 不含 `send_time`；要么放弃该唯一约束（幂等会退化），要么改用「归档表 + 定期搬迁」的冷热分离。
- **FULLTEXT 的边界**：ngram 对单字/符号不友好，已保留 LIKE 回退；搜索结果排序按 `send_time`，不是相关度。

## 5. 复现与验证

```bash
# 复杂度断言（单测）
mvn -o -B -ntp -Dtest=MessageServiceSearchWindowTest,FrontendMessageWebSocketBroadcastTest test

# 深分页对比
curl -H "Cookie: qqai_token=<JWT>" ".../paged?page=1000&size=50" -w '%{time_total}\n'
curl -H "Cookie: qqai_token=<JWT>" ".../before?beforeRecvMs=<ms>&beforeId=<id>&size=50" -w '%{time_total}\n'
```
