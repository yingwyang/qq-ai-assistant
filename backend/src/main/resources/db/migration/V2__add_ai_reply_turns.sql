-- AI 自动回复的多轮上下文记忆。
-- 私聊按 private_<QQ>、群聊按群号聚合；只保存机器人成功发出的问答对。
CREATE TABLE IF NOT EXISTS ai_reply_turns (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    scope_type  VARCHAR(16)  NOT NULL COMMENT 'PRIVATE / GROUP',
    scope_id    VARCHAR(64)  NOT NULL COMMENT '私聊 private_<QQ>，群聊群号',
    user_qq     VARCHAR(20)  NULL,
    question    TEXT         NOT NULL,
    answer      TEXT         NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_ai_reply_scope (scope_type, scope_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 自动回复的最近问答，用于多轮上下文';
