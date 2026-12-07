DROP DATABASE IF EXISTS qq_part_probe;
CREATE DATABASE qq_part_probe CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE TABLE qq_part_probe.messages LIKE qq_chat.messages;

-- 阻断 1（实测 ERROR 1214）：InnoDB 分区表不支持 FULLTEXT 索引，
-- 分区前必须先砍掉 ft_messages_content —— 全文搜索功能下线。
ALTER TABLE qq_part_probe.messages DROP INDEX ft_messages_content;

-- 阻断 2（实测 ERROR 1659）：send_time 是 TIMESTAMP，不能做分区列；
-- 要分区必须先把列类型改成 DATETIME（表结构 + 实体语义 + 时区处理一起改）。
ALTER TABLE qq_part_probe.messages MODIFY send_time datetime NOT NULL;

-- 阻断 3：所有唯一键都必须包含分区列，幂等键 uk_group_msgid 被迫加入 send_time
ALTER TABLE qq_part_probe.messages
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (id, send_time),
  DROP INDEX uk_group_msgid,
  ADD UNIQUE KEY uk_group_msgid (group_id, message_id, send_time);

-- 真实数据只覆盖 2026-12-05 ~ 12-07 三天，用按天分区才能看出剪枝差异
ALTER TABLE qq_part_probe.messages
  PARTITION BY RANGE COLUMNS (send_time) (
    PARTITION p20261205 VALUES LESS THAN ('2026-12-06'),
    PARTITION p20261206 VALUES LESS THAN ('2026-12-07'),
    PARTITION p20261207 VALUES LESS THAN ('2026-12-08'),
    PARTITION pmax VALUES LESS THAN (MAXVALUE)
  );

INSERT INTO qq_part_probe.messages SELECT * FROM qq_chat.messages;
