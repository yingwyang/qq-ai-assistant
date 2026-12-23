-- Leave room for the encryption envelope and Base64 without shrinking legacy limits.
ALTER TABLE user_settings
    MODIFY COLUMN providers MEDIUMTEXT NULL,
    MODIFY COLUMN astrbot_api_key TEXT NULL,
    MODIFY COLUMN llm_api_key TEXT NULL;
