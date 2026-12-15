-- 邀请码注册（可选开关 app.registration.require-invite，默认 false）。
CREATE TABLE IF NOT EXISTS invite_codes (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    code        VARCHAR(32)  NOT NULL,
    max_uses    INT          NOT NULL DEFAULT 1,
    used_count  INT          NOT NULL DEFAULT 0,
    expires_at  DATETIME(6)  NULL,
    active      BIT(1)       NOT NULL DEFAULT b'1',
    note        VARCHAR(200) NULL,
    created_by  VARCHAR(64)  NULL,
    created_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_invite_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '注册邀请码';
