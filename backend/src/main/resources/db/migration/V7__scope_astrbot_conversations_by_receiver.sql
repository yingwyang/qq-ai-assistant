-- AstrBot 网页对话按「消息接收账号」隔离。user_qq 表示登录用户资料，不能替代 self_qq。
-- 新群聊会话由应用写入接收账号（普通 QQ 号或 official）；未选群时的普通对话保持 NULL。
ALTER TABLE astrbot_conversations
    ADD COLUMN self_qq VARCHAR(20) NULL COMMENT '会话绑定的消息接收账号；普通无群对话为 NULL' AFTER group_id;

CREATE INDEX idx_conv_user_group_self_time
    ON astrbot_conversations (user_id, group_id, self_qq, time_updated);

-- 兼容既有记录：仅当该用户在该群恰好只有一个有效绑定账号时，才能无歧义回填。
-- 同群绑定多个账号、official、私聊及普通对话的旧记录保留 NULL，绝不由服务端猜测归属；
-- 这些群会话不出现在账号作用域接口中，原行和消息不删除。
UPDATE astrbot_conversations c
JOIN (
    SELECT c2.id AS conversation_row_id, MIN(b.qq_number) AS resolved_self_qq
    FROM astrbot_conversations c2
    JOIN user_qq_bindings b
      ON b.user_id = c2.user_id AND b.active = 1
    JOIN chat_groups g
      ON g.group_id = c2.group_id
     AND g.owner_qq = b.qq_number AND g.active = 1
    WHERE c2.group_id IS NOT NULL AND c2.self_qq IS NULL
    GROUP BY c2.id
    HAVING COUNT(DISTINCT b.qq_number) = 1
) resolved ON resolved.conversation_row_id = c.id
SET c.self_qq = resolved.resolved_self_qq;

-- 群日报同样由接收账号各自的聊天副本生成：先加列并仅无歧义回填历史行，
-- 再把「每群每天一条」升级为「每群、每天、每接收账号一条」。旧歧义/未归属行保留 self_qq=NULL。
ALTER TABLE group_digest
    ADD COLUMN self_qq VARCHAR(20) NULL COMMENT '生成日报使用的消息接收账号；历史未归属为 NULL' AFTER group_id;

UPDATE group_digest d
JOIN (
    SELECT c2.group_id, MIN(b.qq_number) AS resolved_self_qq
    FROM astrbot_conversations c2
    JOIN user_qq_bindings b
      ON b.user_id = c2.user_id AND b.active = 1
    JOIN chat_groups g
      ON g.group_id = c2.group_id
     AND g.owner_qq = b.qq_number AND g.active = 1
    WHERE c2.group_id IS NOT NULL
    GROUP BY c2.group_id
    HAVING COUNT(DISTINCT b.qq_number) = 1
) resolved ON resolved.group_id = d.group_id
SET d.self_qq = resolved.resolved_self_qq
WHERE d.self_qq IS NULL;

ALTER TABLE group_digest
    DROP INDEX uk_group_digest_group_date,
    ADD UNIQUE KEY uk_group_digest_group_date_self (group_id, digest_date, self_qq);
