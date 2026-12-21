-- 只读审计：多账号作用域迁移后仍为 self_qq IS NULL 的会话与群日报。
-- 本文件只包含 SELECT；不得在此加入 UPDATE/DELETE/INSERT/DDL。
--
-- 使用方法：
--   mysql -u <user> -p --default-character-set=utf8mb4 qq_chat < backend/scripts/audit_legacy_scope_records.sql
--
-- 判定原则：
-- 1. 只有 chat_groups 唯一 active owner、该 owner 唯一 user 绑定、messages 唯一 self_qq 副本，
--    且不存在 active 官方群绑定时，才标为 EVIDENCE_READY；
-- 2. EVIDENCE_READY 只是建议人工复核的候选，不自动回填；
-- 3. AMBIGUOUS / UNASSIGNABLE / VALID_GENERAL 均不应猜测归属。

SELECT 'astrbot_conversations' AS table_name,
       COUNT(*) AS total_rows,
       SUM(self_qq IS NULL) AS null_scope_rows,
       SUM(self_qq IS NOT NULL) AS assigned_rows
FROM astrbot_conversations
UNION ALL
SELECT 'group_digest',
       COUNT(*),
       SUM(self_qq IS NULL),
       SUM(self_qq IS NOT NULL)
FROM group_digest;

SELECT CASE
         WHEN c.group_id IS NULL THEN 'VALID_GENERAL'
         WHEN (
           SELECT COUNT(*)
           FROM chat_groups cg
           WHERE cg.group_id = c.group_id AND cg.active = 1
         ) = 1
         AND (
           SELECT COUNT(*)
           FROM chat_groups cg
           JOIN user_qq_bindings b
             ON b.qq_number = cg.owner_qq AND b.active = 1
           WHERE cg.group_id = c.group_id AND cg.active = 1 AND b.user_id = c.user_id
         ) = 1
         AND (
           SELECT COUNT(DISTINCT m.self_qq)
           FROM messages m
           WHERE m.group_id = c.group_id
             AND m.deleted = 0
             AND m.self_qq IS NOT NULL
             AND m.self_qq <> ''
         ) = 1
         AND NOT EXISTS (
           SELECT 1 FROM official_group_bindings ogb
           WHERE ogb.group_openid = c.group_id AND ogb.active = 1
         )
         THEN 'LEGACY_GROUP_EVIDENCE_READY'
         ELSE 'LEGACY_GROUP_AMBIGUOUS_OR_UNASSIGNABLE'
       END AS classification,
       c.id,
       c.user_id,
       c.group_id,
       c.archived,
       c.message_count,
       c.time_created,
       c.time_updated,
       (
         SELECT COUNT(*)
         FROM chat_groups cg
         WHERE cg.group_id = c.group_id AND cg.active = 1
       ) AS active_owner_count,
       (
         SELECT GROUP_CONCAT(DISTINCT cg.owner_qq ORDER BY cg.owner_qq SEPARATOR ',')
         FROM chat_groups cg
         WHERE cg.group_id = c.group_id AND cg.active = 1
       ) AS active_owner_qs,
       (
         SELECT COUNT(*)
         FROM user_qq_bindings b
         WHERE b.user_id = c.user_id AND b.active = 1
       ) AS user_active_binding_count,
       (
         SELECT GROUP_CONCAT(DISTINCT b.qq_number ORDER BY b.qq_number SEPARATOR ',')
         FROM user_qq_bindings b
         WHERE b.user_id = c.user_id AND b.active = 1
       ) AS user_active_qqs,
       (
         SELECT COUNT(DISTINCT m.self_qq)
         FROM messages m
         WHERE m.group_id = c.group_id
           AND m.deleted = 0
           AND m.self_qq IS NOT NULL
           AND m.self_qq <> ''
       ) AS message_scope_count,
       (
         SELECT GROUP_CONCAT(DISTINCT m.self_qq ORDER BY m.self_qq SEPARATOR ',')
         FROM messages m
         WHERE m.group_id = c.group_id
           AND m.deleted = 0
           AND m.self_qq IS NOT NULL
           AND m.self_qq <> ''
       ) AS message_scopes
FROM astrbot_conversations c
WHERE c.self_qq IS NULL
ORDER BY c.group_id IS NOT NULL DESC, c.group_id, c.user_id, c.id;

WITH digest_evidence AS (
  SELECT d.id,
         d.group_id,
         d.digest_date,
         d.message_count,
         d.created_at,
         (
           SELECT COUNT(*)
           FROM chat_groups cg
           WHERE cg.group_id = d.group_id AND cg.active = 1
         ) AS active_owner_count,
         (
           SELECT MIN(cg.owner_qq)
           FROM chat_groups cg
           WHERE cg.group_id = d.group_id AND cg.active = 1
         ) AS sole_owner_qq,
         (
           SELECT MIN(b.user_id)
           FROM chat_groups cg
           JOIN user_qq_bindings b
             ON b.qq_number = cg.owner_qq AND b.active = 1
           WHERE cg.group_id = d.group_id AND cg.active = 1
         ) AS sole_owner_user_id,
         (
           SELECT COUNT(DISTINCT m.self_qq)
           FROM messages m
           WHERE m.group_id = d.group_id
             AND m.deleted = 0
             AND m.self_qq IS NOT NULL
             AND m.self_qq <> ''
         ) AS message_scope_count,
         (
           SELECT MIN(m.self_qq)
           FROM messages m
           WHERE m.group_id = d.group_id
             AND m.deleted = 0
             AND m.self_qq IS NOT NULL
             AND m.self_qq <> ''
         ) AS sole_message_scope,
         (
           SELECT COUNT(*)
           FROM official_group_bindings ogb
           WHERE ogb.group_openid = d.group_id AND ogb.active = 1
         ) AS active_official_binding_count
  FROM group_digest d
  WHERE d.self_qq IS NULL
)
SELECT CASE
         WHEN active_owner_count = 1
          AND sole_owner_user_id IS NOT NULL
          AND message_scope_count = 1
          AND sole_message_scope = sole_owner_qq
          AND active_official_binding_count = 0
         THEN 'LEGACY_DIGEST_EVIDENCE_READY'
         ELSE 'LEGACY_DIGEST_AMBIGUOUS_OR_UNASSIGNABLE'
       END AS classification,
       id,
       group_id,
       digest_date,
       message_count,
       created_at,
       active_owner_count,
       sole_owner_qq,
       sole_owner_user_id AS suggested_target_user_id,
       message_scope_count,
       sole_message_scope AS suggested_self_qq,
       active_official_binding_count
FROM digest_evidence
ORDER BY group_id, digest_date, id;
