# QQ 自动回复验收记录（2026-12-15）

## 环境与基线

- 后端：8081（`qq-ai-assistant-1.0-SNAPSHOT.jar`），sidecar：8099，前端：5173
- 管理员 JWT 与普通用户 JWT 均为验收当天新签
- 验收前配置快照（已落盘，重启后核对一致）：

```json
{
  "enabled": true,
  "privateEnabled": false,
  "groupEnabled": true,
  "groupWhitelist": "1082243522",
  "groupBlacklist": "",
  "userWhitelist": "",
  "userBlacklist": ""
}
```

## 回归结果

- 后端全量 `mvn -B -ntp test`：**609 用例，Failures 0，Errors 0，Skipped 0，exit 0**（2026-12-15 03:07–03:22）；最终补齐补索引查询过滤后再次全量运行：仍为 **609 用例全通过，exit 0**（2026-12-15 04:04–04:19）
- 前端：`npm run guard` 通过；`npm run build` 通过
- 浏览器（普通用户 JWT，亮/暗主题）：用户中心 6 个标签均可打开；「新手指南」弹窗可打开；控制台 0 报错
- 修改 `MessageRepository` 补索引查询（对齐 `KbChunker`：去掉 `[CQ:...]` 后不足 2 字的消息不计入待索引，避免 `reindex` 卡在短消息上）后：`Kb*Test` 5 个测试类共 18 用例通过，随后 `mvn package` 成功

## 自动回复验收矩阵

通过 `/api/napcat/webhook` 注入 OneBot 事件，所有模拟入站消息均只在测试群 `1082243522` 或假群/假 QQ 上验证。

| 场景 | 结果 | 证据 |
|---|---|---|
| 私聊关闭（privateEnabled=false） | 通过：只入库、不回复 | 模拟事件 message_id `8800000001` 落库到 `private_900000001`（行 id 106995）；无「私聊 AI 回复」日志 |
| 群普通消息（非 @） | 通过：不触发 | 群 `1082243522` 行 id 106998 入库；无回复 |
| 非白名单群 @机器人 | 通过：拒绝 | 假群 `900000003` 行 id 107001 入库；无回复日志 |
| 机器人自身消息 @自己 | 通过：不触发（防自循环） | 行 id 107003，`is_self_message=1`；无回复 |
| 测试群 `1082243522` @机器人 | 通过：触发并发送 | 行 id 107004；日志 `群聊 AI 回复已发送 groupId=1082243522, user=900000002, len=6`；OneBot 发送成功回传为登录账号消息 |
| 配置持久化 | 通过：重启 8081 后配置仍为测试群白名单 | 重启前后 GET `/api/admin/ai-reply/config` 完全一致（persisted=True） |

补充说明：

- 白黑名单优先级的穷举（总开关关闭、黑名单优先、私聊开关等）由单测 `AiReplySettingsServiceTest`（3 例）、`GroupMessageReplyServiceTest`（2 例）、`PrivateMessageReplyServiceTest`（3 例）覆盖。
- 群聊触发判定要求消息内容包含 `[CQ:at,qq=<登录QQ>]`；普通消息、@ 他人不触发。

## 清理与恢复

- 已按 id 精确删除验收产生的模拟消息（106995、106998、107001、107003、107004）、对应 `message_embedding`、临时群 `900000003` 与 `private_900000001`
- 真实测试群 `1082243522` 中由机器人发出的一条验收回复保留（属于真机发送结果）
- 验收后配置保持原样（仅测试群白名单开启），未修改其他群或真实用户

## 备注

- 验收中发现：OneBot 合成消息若使用非数字 `message_id`，入库时 `message_id` 会变为 0，并与群内已有 0 号消息触发重复判定；因此本次验收统一使用数字 `message_id`。
- 验收中发现并修复：`countKbPending` / `countKbEligible` / `findIdsForKbIndex` 原先把清理后不足 2 字的消息（含先去除 `[CQ:...]` 后才不足 2 字的回复）也计入待索引，导致 `reindex` 永远卡在短消息上；现已加 `CHAR_LENGTH(TRIM(REGEXP_REPLACE(m.content, '\\[CQ:[^]]*\\]', ' '))) >= 2` 过滤（`KbChunker` 本身会跳过这类消息）。
