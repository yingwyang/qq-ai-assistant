-- 保守回填 2026-12-21 审计确认证据链完整的 11 条历史群日报。
-- 只处理固定 (id, group_id) 对；7 条旧群会话和多账号歧义记录继续保留 self_qq=NULL。
-- 证据条件：群仅一个 active owner、该 owner 仅一个 active 用户绑定、群消息仅一个
-- 非空 self_qq 且与 owner 一致、不存在 active 官方群绑定。
-- 重复执行时 d.self_qq IS NULL 会让更新行数变为 0；若目标键已存在，唯一键会使迁移失败，
-- 不会覆盖已有日报或猜测其他归属。
UPDATE group_digest d
JOIN (
    SELECT 1 AS id, '497537606' AS group_id
    UNION ALL SELECT 2, '1092812491'
    UNION ALL SELECT 4, '1134557346'
    UNION ALL SELECT 5, '1121567934'
    UNION ALL SELECT 6, '625807219'
    UNION ALL SELECT 7, '511639194'
    UNION ALL SELECT 8, '497537606'
    UNION ALL SELECT 9, '894432977'
    UNION ALL SELECT 10, '697381755'
    UNION ALL SELECT 11, '625807219'
    UNION ALL SELECT 12, '114621418'
) target
  ON target.id = d.id
 AND target.group_id = d.group_id
JOIN chat_groups cg
  ON cg.group_id = d.group_id
 AND cg.active = 1
SET d.self_qq = cg.owner_qq
WHERE d.self_qq IS NULL
  AND cg.owner_qq IS NOT NULL
  AND cg.owner_qq <> ''
  AND (
      SELECT COUNT(*)
      FROM chat_groups cg2
      WHERE cg2.group_id = d.group_id AND cg2.active = 1
  ) = 1
  AND (
      SELECT COUNT(*)
      FROM user_qq_bindings b
      WHERE b.qq_number = cg.owner_qq AND b.active = 1
  ) = 1
  AND (
      SELECT COUNT(DISTINCT m.self_qq)
      FROM messages m
      WHERE m.group_id = d.group_id
        AND m.deleted = 0
        AND m.self_qq IS NOT NULL
        AND m.self_qq <> ''
  ) = 1
  AND (
      SELECT MIN(m.self_qq)
      FROM messages m
      WHERE m.group_id = d.group_id
        AND m.deleted = 0
        AND m.self_qq IS NOT NULL
        AND m.self_qq <> ''
  ) = cg.owner_qq
  AND NOT EXISTS (
      SELECT 1
      FROM official_group_bindings ogb
      WHERE ogb.group_openid = d.group_id AND ogb.active = 1
  );
