# 最终验收收口报告（2026-12-21）

## 结论

本轮完成了四件事：

1. 修复邀请码列表并列时间排序问题，使后端全量测试恢复全绿。
2. 收口同一用户同群多接收账号切换时的前端慢响应竞态，并补真实浏览器验收。
3. 只读盘点 MySQL 中迁移后仍为 `self_qq IS NULL` 的会话与群日报，给出证据分类和只读审计 SQL。
4. 重新打包/启动后端并运行本地健康巡检与核心回归。

本轮没有提交或推送。

## 一、邀请码排序修复

### 根因

`InviteCodeService.list()` 只按 `createdAt DESC` 查询。快速连续创建时时间可能落在同一数据库精度内，缺少次级排序键会让结果顺序依赖数据库，管理端“最新创建在前”不稳定。

### 修复

- `InviteCodeRepository` 改为 `findTop100ByOrderByCreatedAtDescIdDesc()`。
- `InviteCodeService.list()` 使用新查询。
- `InviteCodeServiceIntegrationTest` 明确把两条记录设为相同 `createdAt`，断言较新的 ID 排在前，避免依赖机器时钟精度。

## 二、多账号前端慢响应收口

### 修复内容

- `AstrBotChat.vue`
  - 新增作用域 epoch + `conversationLoadSeq`；作用域为 `userId + groupId + selfQq`。
  - 会话列表、会话详情、新建、删除、发送、分析、恢复均只接受当前作用域响应。
  - 同一作用域内连续打开多个会话也只接受最后一次加载结果。
  - 会话详情在两次读取都成功前不覆盖标题/消息；失败时保留原现场。
  - 切换账号时同时失效在途请求并清空旧消息、当前会话、确认框、待发图片、输入与 loading 状态。
  - 旧请求的 `finally` 不再关闭新作用域的 loading / imageUploading 状态。
- `useChatDigest.js`
  - 切换作用域重置生成/推送/导出状态。
  - 旧请求的 `finally` 仅在序号与上下文仍匹配时清除状态。
- `useChatMessages.js`
  - 群/接收账号切换时立即清空旧消息与日报。
  - 首屏、加载更多、增量轮询、未读数与成员响应都绑定当前 `groupId + selfQq`。

### 浏览器验收

新增 `frontend/scripts/e2e-account-scope.mjs`，15 项断言，全部接口 mock，不写真实库、不调用模型。覆盖：

- 同一群号下两个接收账号的消息、日报与会话分别按各自 `selfQq` 请求。
- 切号瞬间不继续显示上一账号的消息与日报。
- 迟到的旧账号消息、日报、会话详情不覆盖新账号。
- 迟到的旧账号 AstrBot 回复不写入新账号消息区、当前会话或 localStorage。
- 旧发送请求的 `finally` 不让新账号卡在“发送中”。
- 迟到的新建会话响应不污染新账号列表/当前会话。

同时把旧 `check-chat-history-states.mjs` 更新到作用域 localStorage 键并纳入 `e2e-all`。

## 三、遗留 `self_qq IS NULL` 记录只读盘点

只读审计脚本：`backend/scripts/audit_legacy_scope_records.sql`。脚本只含 `SELECT`，不自动回填。

### 当前计数

| 表 | 总行数 | `self_qq IS NULL` | 已归属 |
|---|---:|---:|---:|
| `astrbot_conversations` | 28 | 26 | 2 |
| `group_digest` | 12 | 11 | 1 |

### 旧会话分类

- **19 条 `VALID_GENERAL`**：`group_id IS NULL` 的通用网页对话，`self_qq=NULL` 是正常语义，应继续允许在通用对话中使用。
- **6 条 `LEGACY_GROUP_AMBIGUOUS_OR_UNASSIGNABLE`**：`user_id=2`、群 `1082243522`，记录 ID `21,24,25,26,27,32`。
  - 该群有 3 个 active owner；
  - 该用户有 2 个 active QQ 绑定；
  - 非删除消息存在 2 个 `self_qq` 副本；
  - 无法无歧义判断每条会话属于哪个接收账号，应继续隐藏，不猜测回填。
- **1 条 `LEGACY_GROUP_AMBIGUOUS_OR_UNASSIGNABLE`**：记录 ID `23`，`user_id=3`、群 `1121567934`。
  - 该用户当前没有 active QQ 绑定；
  - 即使群消息只有单个接收账号，也不能证明该会话属于那个绑定；
  - 继续隐藏并保留原件。
- **0 条旧群会话达到 EVIDENCE_READY**。

### 旧群日报分类

11 条全部为 `LEGACY_DIGEST_EVIDENCE_READY`：

- 对应群均只有 1 个 active owner；
- owner 有唯一有效用户绑定；
- 非删除消息只有一个 `self_qq`；
- 该 `self_qq` 与唯一 owner 相同；
- 不存在 active 官方群绑定。

当前只读审计的建议目标是 `user_id=2`，`suggested_self_qq` 为各群唯一 owner/消息接收账号；具体值由审计 SQL 现场输出，本轮未执行任何 `UPDATE`。

### 处置建议

1. 19 条通用对话不改。
2. 7 条旧群会话继续 `NULL` 隐藏；如将来要恢复，必须找到旧登录/审计/消息内容之外的可靠证据并人工逐条确认。
3. 11 条旧日报可进入“人工复核后回填”候选：先备份，再以固定 ID、`self_qq IS NULL` 和现场证据子查询同时作为条件做一次性 V8/数据修复，并在提交后核对更新行数与重复唯一键。
4. 不在启动迁移里自动执行这次回填，避免证据在后续时间变化后静默扩大影响面。

## 四、验证结果

### 后端

- 全量：`mvn -o -B -ntp -q -DforkCount=0 test`
- 结果：**753 项 / 0 失败 / 0 错误 / 1 跳过**。
- 跳过项：`OfficialReplySequencerRedisTest.luaIncrementsTtlAndLimit`（需要 Redis 环境）。
- 新增/相关测试此前定向运行全部通过，`ErrorLeakGuardTest` 通过。
- `mvn -o -B -ntp -q -DskipTests package` 通过，产物已用于重启本地后端。

### 前端

- `npm run guard`：全部通过。
- `npm run build`：通过，867 个模块完成构建。
- 浏览器回归：
  - `check-chat-history-states.mjs`：14 项通过。
  - `e2e-account-scope.mjs`：15 项通过。
  - 合计 `2/2`，总耗时约 `17.2s`。

### 本机运行

- `8081` 后端：新 jar 启动，健康检查 `status=ok`。
- `5173` 前端：运行中。
- `3080` DSH、`8000` GPT-SoVITS：运行中。
- `check-qqai.ps1`：**PASS 16 / WARN 3 / FAIL 0**。
  - WARN 为最近日志含测试/已知噪声、NapCat 6099 与 ComfyUI 8188 未启动。

## 五、剩余边界

- 尚未发布到实际远端环境；本地数据库与远端前置版本需要单独备份/核对。
- 11 条证据就绪的旧日报仍保持 `self_qq=NULL`，等待用户明确授权人工复核与数据修复。
- 7 条无法判定的旧群会话继续隐藏，不做猜测归属。
- 本轮只运行了与改动直接相关的两项浏览器回归，未串行跑完 `e2e-all` 中所有历史用例；全量 `guard`、`build` 与后端 753 项测试均通过。
- 无提交、无推送。
