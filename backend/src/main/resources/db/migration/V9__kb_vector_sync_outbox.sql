-- Durable vector sync task. One row per message; newer events coalesce into the latest operation.
CREATE TABLE `kb_vector_sync` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_id` BIGINT NOT NULL,
  `operation` VARCHAR(20) NOT NULL,
  `status` VARCHAR(20) NOT NULL,
  `model` VARCHAR(128) NOT NULL,
  `payload_hash` VARCHAR(64) NULL,
  `attempts` INT NOT NULL DEFAULT 0,
  `next_retry_at` DATETIME(6) NOT NULL,
  `last_error` TEXT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kb_vector_sync_message` (`message_id`),
  KEY `idx_kb_vector_sync_due` (`status`, `next_retry_at`),
  KEY `idx_kb_vector_sync_updated` (`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
