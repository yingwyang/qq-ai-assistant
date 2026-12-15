# AI 自动回复的多轮上下文记忆

> 版本：2026-12-15。表：`ai_reply_turns`（Flyway `V2__add_ai_reply_turns.sql`）。
> 目标：让私聊/群聊的自动回复能接上最近几轮问答，而不是每条都从零开始。

## 1. 行为

| 项 | 说明 |
|---|---|
| 作用域 | 私聊 `scope_type=PRIVATE, scope_id=private_<对方QQ>`；群聊 `scope_type=GROUP, scope_id=<群号>` |
| 写入时机 | 只在回复**发送成功**后写入一轮（问题 + 回答）；生成失败、空回复、发送失败都不写 |
| 读取 | 生成前取最近 `max-turns`（默认 6）轮，按时间正序拼进提示词；总字数受 `max-chars`（默认 1200）限制 |
| 裁剪 | 每个作用域最多保留 `keep-per-scope`（默认 50）轮，超出删除最旧记录 |
| 失败处理 | 记忆读写异常只记日志，不影响正常回复 |
| 提示词 | 形如 `【最近的 AI 对话】（仅作上下文，不要逐句复述）` + `对方: … / 你: …` |

## 2. 配置

`application.yml`：

```yaml
qqai:
  ai-reply-memory:
    enabled: true          # QQAI_AI_REPLY_MEMORY_ENABLED
    max-turns: 6           # QQAI_AI_REPLY_MEMORY_MAX_TURNS
    max-chars: 1200        # QQAI_AI_REPLY_MEMORY_MAX_CHARS
    keep-per-scope: 50     # QQAI_AI_REPLY_MEMORY_KEEP_PER_SCOPE
```

这些值在启动时读取，修改后重启生效。关闭方式：设 `QQAI_AI_REPLY_MEMORY_ENABLED=false`（不会删除历史，只是不读不写）。

## 3. 数据表

```sql
CREATE TABLE ai_reply_turns (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    scope_type  VARCHAR(16)  NOT NULL,   -- PRIVATE / GROUP
    scope_id    VARCHAR(64)  NOT NULL,   -- private_<QQ> 或群号
    user_qq     VARCHAR(20)  NULL,
    question    TEXT         NOT NULL,
    answer      TEXT         NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_ai_reply_scope (scope_type, scope_id, id)
);
```

迁移由 Flyway 执行（`V2__add_ai_reply_turns.sql`），生产库 2026-12-15 已应用并验证表结构。

## 4. 验证

| 验证项 | 结果 |
|---|---|
| `AiReplyMemoryServiceTest`（5） | 禁用不读写、正序渲染、字数预算截断、写入与裁剪、空问题忽略 |
| `PrivateMessageReplyServiceTest`（5） | 提示词含记忆、成功发送后写入、发送失败不写 |
| `GroupMessageReplyServiceTest`（3） | 同上（群聊） |
| `AiReplyMemoryIntegrationTest`（3，H2 真实仓储） | 写入/渲染顺序、超限裁剪、私聊与群聊作用域隔离 |
| Flyway | 生产库 `flyway_schema_history`：版本 2 `add ai reply turns`，success=1；`DESCRIBE ai_reply_turns` 与实体一致 |
| 真机 QQ 验收 | **待做**：AstrBot（6185）与 OneBot/SnowLuma（3000/3001）夜间未运行，联调留到服务在线时（测试群 `1082243522` 发两条 @，观察第二条回答是否引用第一条 + 表内 2 行） |

## 5. 回滚

1. 设 `QQAI_AI_REPLY_MEMORY_ENABLED=false` 并重启 → 不再读写记忆（表保留）。
2. 需要彻底移除：代码回退 + 新增迁移 `V3__drop_ai_reply_turns.sql`（不要直接删表，保持迁移历史一致）。

## 6. 已知限制

- 群聊记忆只记录「@机器人 并成功回复」的轮次，不含群成员之间的闲聊。
- 记忆按 QQ 号/群号全局共享：同一个人在不同会话互不影响；同一群的所有人共享群聊记忆。
- 未做记忆摘要或向量召回，轮数/字数超限直接丢弃最旧内容。
- 无后台查看/清理入口（需要时可直接 SQL 或后续加管理接口）。
