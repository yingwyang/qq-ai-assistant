-- Flyway 基线：2026-12-15 从生产库 qq_chat 导出的结构（31 张表）。
-- 新库首次启动会执行本脚本建表；已有库通过 baseline-on-migrate 标记为版本 1，不重复执行。
-- 后续结构变更一律新增 V2__xxx.sql，不再依赖 Hibernate ddl-auto。


/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `astrbot_conversations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `archived` bit(1) DEFAULT NULL,
  `context_json` text COLLATE utf8mb4_unicode_ci,
  `conversation_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint DEFAULT NULL COMMENT '系统用户ID（关联users.id）',
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `message_count` int DEFAULT NULL,
  `model` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `time_archived` datetime(6) DEFAULT NULL,
  `time_created` datetime(6) DEFAULT NULL,
  `time_updated` datetime(6) DEFAULT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `total_tokens` int DEFAULT NULL,
  `user_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_qq` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_l2769rh5bkh8vb9r3obbq3lt0` (`conversation_id`),
  KEY `idx_conv_group_user` (`group_id`,`user_qq`),
  KEY `idx_conv_time` (`time_updated`),
  KEY `idx_conv_archived` (`archived`),
  KEY `idx_conv_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `astrbot_messages` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `completion_tokens` int DEFAULT NULL,
  `content` text COLLATE utf8mb4_unicode_ci,
  `conversation_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `data` text COLLATE utf8mb4_unicode_ci,
  `message_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `model` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `prompt_tokens` int DEFAULT NULL,
  `role` enum('USER','ASSISTANT','SYSTEM') COLLATE utf8mb4_unicode_ci NOT NULL,
  `time_created` datetime(6) DEFAULT NULL,
  `time_updated` datetime(6) DEFAULT NULL,
  `tokens` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_sxq7q86bfdf1rp71gymbsb5dp` (`message_id`),
  KEY `idx_msg_conversation` (`conversation_id`,`time_created`),
  KEY `idx_msg_role` (`role`),
  KEY `idx_msg_time` (`time_created`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `audit_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `action` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `detail` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `result` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `target` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `timestamp` datetime(6) DEFAULT NULL,
  `username` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_audit_username` (`username`),
  KEY `idx_audit_action` (`action`),
  KEY `idx_audit_timestamp` (`timestamp`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bots` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `last_error` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `napcat_port` int NOT NULL,
  `onebot_port` int NOT NULL,
  `onebot_token` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `qq_number` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `started_at` datetime(6) DEFAULT NULL,
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `workdir` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `agent_token` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `last_heartbeat_at` datetime(6) DEFAULT NULL,
  `onebot_url` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `runtime_type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL,
  `webui_url` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `agent_url` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_bot_napcat_port` (`napcat_port`),
  UNIQUE KEY `uk_bot_onebot_port` (`onebot_port`),
  UNIQUE KEY `uk_bot_qq` (`qq_number`),
  KEY `idx_bot_owner` (`owner_user_id`),
  KEY `idx_bot_qq` (`qq_number`),
  KEY `idx_bot_ports` (`napcat_port`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `chat_groups` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `avatar` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `group_name` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `joined_time` datetime(6) DEFAULT NULL,
  `member_count` int DEFAULT NULL,
  `owner_qq` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `group_type` varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `bot_id` bigint DEFAULT '1',
  `last_recv_ms` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_owner` (`group_id`,`owner_qq`),
  KEY `idx_group_id` (`group_id`),
  KEY `idx_group_name` (`group_name`),
  KEY `idx_owner_qq` (`owner_qq`),
  KEY `idx_bot_group` (`bot_id`,`group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `credit_rule` (
  `id` bigint NOT NULL,
  `admin_free` bit(1) NOT NULL,
  `completion_rate` int NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `default_cost_per_msg` int NOT NULL,
  `min_cost` int NOT NULL,
  `new_user_bonus` int NOT NULL,
  `plan_duration_days` int NOT NULL,
  `plan_lite_credit` int NOT NULL,
  `plan_lite_price` decimal(10,2) NOT NULL,
  `plan_pro_credit` int NOT NULL,
  `plan_pro_plus_credit` int NOT NULL,
  `plan_pro_plus_price` decimal(10,2) NOT NULL,
  `plan_pro_price` decimal(10,2) NOT NULL,
  `plan_ultra_credit` int NOT NULL,
  `plan_ultra_price` decimal(10,2) NOT NULL,
  `prompt_rate` int NOT NULL,
  `sign_in_points` int NOT NULL,
  `token_unit` int NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `analyze_base_cost` int NOT NULL,
  `analyze_cost_per_msg` int NOT NULL,
  `analyze_type_rates` varchar(2000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `image_extra_cost` int NOT NULL,
  `model_rates` varchar(2000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `monthly_free_quota` int NOT NULL,
  `overtax_rate` double NOT NULL,
  `tts_chars_per_credit` int NOT NULL,
  `tts_min_cost` int NOT NULL,
  `all_tier_discount` double NOT NULL,
  `context_extra_cost_per_msg` int NOT NULL,
  `context_free_msg_count` int NOT NULL,
  `daily_cap_cost` int NOT NULL,
  `large_month_card_discount` double NOT NULL,
  `small_month_card_discount` double NOT NULL,
  `tiered_discount_thresholds` varchar(2000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `plan_mega_price` decimal(10,2) NOT NULL DEFAULT '648.00',
  `plan_mega_credit` int NOT NULL DEFAULT '100000',
  `plan_small_month_card_price` decimal(10,2) NOT NULL DEFAULT '30.00',
  `plan_small_month_card_credit` int NOT NULL DEFAULT '3000',
  `plan_small_month_card_daily_bonus` int NOT NULL DEFAULT '100',
  `plan_large_month_card_price` decimal(10,2) NOT NULL DEFAULT '68.00',
  `plan_large_month_card_credit` int NOT NULL DEFAULT '8000',
  `plan_large_month_card_daily_bonus` int NOT NULL DEFAULT '300',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `credit_transaction` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `admin_user_id` bigint DEFAULT NULL,
  `amount` int NOT NULL,
  `balance_after` int NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `direction` enum('IN','OUT') COLLATE utf8mb4_unicode_ci NOT NULL,
  `related_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `remark` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `type` enum('NEW_USER_BONUS','SIGN_IN','AI_CONSUMPTION','AI_CHAT','AI_ANALYZE','TTS_SYNTHESIS','SUBSCRIPTION_PURCHASE','REFUND','ADMIN_GRANT','ADMIN_DEDUCT','EXPIRE','MONTHLY_CARD_DAILY','CASH_INCOME','CASH_EXPENSE') COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  `cash_amount` decimal(12,2) DEFAULT NULL,
  `cash_category` varchar(30) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_tx_user_id` (`user_id`),
  KEY `idx_tx_user_type` (`user_id`,`type`),
  KEY `idx_tx_created_at` (`created_at`),
  KEY `idx_tx_related_id` (`related_id`),
  KEY `idx_tx_user_created` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `doc_categories` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `parent_id` bigint DEFAULT NULL,
  `slug` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `sort_order` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_76q22uydyl4lmme9m0ug3j7vb` (`slug`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `doc_pages` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `category_id` bigint DEFAULT NULL,
  `content` text COLLATE utf8mb4_unicode_ci,
  `slug` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_n326hn6cbtv5own6y0c0flc4c` (`slug`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `file_records` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `bucket_name` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `duration` int DEFAULT NULL,
  `file_id` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `file_name` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `file_size` bigint DEFAULT NULL,
  `file_type` enum('IMAGE','VIDEO','AUDIO','FILE') COLLATE utf8mb4_unicode_ci NOT NULL,
  `height` int DEFAULT NULL,
  `mime_type` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `object_key` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `storage_type` enum('LOCAL','MINIO','OSS','COS') COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `thumbnail_url` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `uploader_id` bigint DEFAULT NULL,
  `url` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `width` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_23a09dekghyq3n1m8ao2k7dsw` (`file_id`),
  KEY `idx_file_id` (`file_id`),
  KEY `idx_type_time` (`file_type`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_digest` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `digest_date` date NOT NULL,
  `group_id` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `message_count` int DEFAULT NULL,
  `model` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `sentiment` varchar(16) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `summary` text COLLATE utf8mb4_unicode_ci,
  `tags` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_digest_group_date` (`group_id`,`digest_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_list_stats` (
  `user_id` bigint NOT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `unread_count` int NOT NULL DEFAULT '0',
  `refreshed_at` datetime NOT NULL,
  PRIMARY KEY (`user_id`,`group_id`),
  KEY `idx_gls_group` (`group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_pins` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `owner_qq` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `pinned_at` datetime(6) NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_group_owner` (`user_id`,`group_id`,`owner_qq`),
  KEY `idx_pin_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `group_read_state` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `last_read_time` datetime(6) DEFAULT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  `last_seen_message_id` bigint DEFAULT NULL,
  `last_seen_recv_ms` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK9jq2flf5i4sjy0nyrv6minbfv` (`user_id`,`group_id`),
  KEY `idx_user_group` (`user_id`,`group_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `media_objects` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `content_hash` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `file_size` bigint DEFAULT NULL,
  `group_id` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `media_type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL,
  `path` varchar(512) COLLATE utf8mb4_unicode_ci NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_media_hash` (`group_id`,`media_type`,`content_hash`),
  KEY `idx_media_hash` (`content_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_embedding` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `chunk_index` int NOT NULL,
  `chunk_text` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `content_hash` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `dim` int NOT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `message_id` bigint NOT NULL,
  `model` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `vector` text COLLATE utf8mb4_unicode_ci NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_msg_chunk` (`message_id`,`chunk_index`),
  KEY `idx_kb_group` (`group_id`),
  KEY `idx_kb_message` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_reactions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `reaction_count` int NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `emoji_id` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `message_db_id` bigint NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_qq` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_msg_emoji_user` (`message_db_id`,`emoji_id`,`user_qq`),
  KEY `idx_reaction_message` (`message_db_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `messages` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `message_id` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QQ消息唯一ID',
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `group_name` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_id` bigint DEFAULT NULL COMMENT '系统用户ID（关联users.id）',
  `user_qq` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `message_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `content` mediumtext COLLATE utf8mb4_unicode_ci,
  `file_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `at_qq` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `reply_to_message_id` bigint DEFAULT NULL,
  `ai_summary` mediumtext COLLATE utf8mb4_unicode_ci,
  `send_time` timestamp NOT NULL,
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `archived` tinyint(1) DEFAULT '0',
  `processed` tinyint(1) DEFAULT '0',
  `is_self_message` bit(1) NOT NULL,
  `self_qq` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `deleted` bit(1) NOT NULL,
  `deleted_at` datetime(6) DEFAULT NULL,
  `deleted_by` bigint DEFAULT NULL,
  `reply_to_content` text COLLATE utf8mb4_unicode_ci,
  `reply_to_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `forward_content` text COLLATE utf8mb4_unicode_ci,
  `msg_seq` int DEFAULT NULL,
  `raw_msg_time` bigint DEFAULT NULL,
  `server_recv_ms` bigint DEFAULT NULL,
  `mini_app_content` text COLLATE utf8mb4_unicode_ci,
  `media_pending` bit(1) NOT NULL,
  `ai_model` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_sentiment` varchar(16) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_summarized_at` datetime(6) DEFAULT NULL,
  `ai_summary_short` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_tags` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `bot_id` bigint DEFAULT '1',
  `recalled` bit(1) NOT NULL,
  `recalled_at` datetime(6) DEFAULT NULL,
  `media_duration` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_msgid` (`group_id`,`message_id`),
  KEY `idx_group_time` (`group_id`,`send_time`),
  KEY `idx_user_time` (`user_qq`,`send_time`),
  KEY `idx_file_id` (`file_id`),
  KEY `idx_send_time` (`send_time`),
  KEY `idx_archived` (`archived`),
  KEY `idx_group_server_time` (`group_id`,`server_recv_ms`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_group_msgid` (`group_id`,`message_id`),
  KEY `idx_bot_group_time` (`bot_id`,`group_id`,`send_time`),
  FULLTEXT KEY `ft_messages_content` (`content`) /*!50100 WITH PARSER `ngram` */ 
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `messages_archive` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `message_id` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QQ消息唯一ID',
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `group_name` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_id` bigint DEFAULT NULL COMMENT '系统用户ID（关联users.id）',
  `user_qq` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `message_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `content` mediumtext COLLATE utf8mb4_unicode_ci,
  `file_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `at_qq` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `reply_to_message_id` bigint DEFAULT NULL,
  `ai_summary` mediumtext COLLATE utf8mb4_unicode_ci,
  `send_time` timestamp NOT NULL,
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `archived` tinyint(1) DEFAULT '0',
  `processed` tinyint(1) DEFAULT '0',
  `is_self_message` bit(1) NOT NULL,
  `self_qq` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `deleted` bit(1) NOT NULL,
  `deleted_at` datetime(6) DEFAULT NULL,
  `deleted_by` bigint DEFAULT NULL,
  `reply_to_content` text COLLATE utf8mb4_unicode_ci,
  `reply_to_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `forward_content` text COLLATE utf8mb4_unicode_ci,
  `msg_seq` int DEFAULT NULL,
  `raw_msg_time` bigint DEFAULT NULL,
  `server_recv_ms` bigint DEFAULT NULL,
  `mini_app_content` text COLLATE utf8mb4_unicode_ci,
  `media_pending` bit(1) NOT NULL,
  `ai_model` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_sentiment` varchar(16) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_summarized_at` datetime(6) DEFAULT NULL,
  `ai_summary_short` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_tags` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `bot_id` bigint DEFAULT '1',
  `recalled` bit(1) NOT NULL,
  `recalled_at` datetime(6) DEFAULT NULL,
  `media_duration` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_msgid` (`group_id`,`message_id`),
  KEY `idx_group_time` (`group_id`,`send_time`),
  KEY `idx_user_time` (`user_qq`,`send_time`),
  KEY `idx_file_id` (`file_id`),
  KEY `idx_send_time` (`send_time`),
  KEY `idx_archived` (`archived`),
  KEY `idx_group_server_time` (`group_id`,`server_recv_ms`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_group_msgid` (`group_id`,`message_id`),
  KEY `idx_bot_group_time` (`bot_id`,`group_id`,`send_time`),
  FULLTEXT KEY `ft_messages_content` (`content`) /*!50100 WITH PARSER `ngram` */ 
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `monthly_bonus_record` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `bonus_date` date NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKbi3essgpdto0su49j0lb2982n` (`user_id`,`bonus_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `official_bind_codes` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(8) COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `expires_at` datetime(6) NOT NULL,
  `used` bit(1) NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_official_bind_code` (`code`,`used`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `official_group_bindings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `group_openid` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `member_openid` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_official_group_member` (`group_openid`,`member_openid`),
  UNIQUE KEY `uk_official_user_group` (`user_id`,`group_openid`),
  KEY `idx_official_binding_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sign_in_record` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `points` int NOT NULL,
  `sign_in_date` date NOT NULL,
  `streak_days` int NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `idx_signin_user_date` (`user_id`,`sign_in_date`),
  KEY `idx_signin_user_created` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `subscription_order` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `client_ip` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `credit_amount` int NOT NULL,
  `duration_days` int NOT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `metadata` varchar(2000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `order_no` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `paid_at` datetime(6) DEFAULT NULL,
  `payment_method` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `payment_transaction_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `plan_tier` enum('FREE','LITE','PRO','PROPLUS','ULTRA','MEGA','SMALL_MONTH_CARD','LARGE_MONTH_CARD','ALL') COLLATE utf8mb4_unicode_ci NOT NULL,
  `price` decimal(10,2) NOT NULL,
  `refund_admin_user_id` bigint DEFAULT NULL,
  `refund_amount` decimal(10,2) DEFAULT NULL,
  `refund_reason` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `dispute_reason` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `refunded_at` datetime(6) DEFAULT NULL,
  `status` enum('PENDING','PAID','REFUNDED','CANCELLED','EXPIRED','PENDING_REFUND','DISPUTED') COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_agent` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_ndnvxpbvwcm3vv3i73wm6kl6g` (`order_no`),
  UNIQUE KEY `idx_order_no` (`order_no`),
  KEY `idx_order_user_id` (`user_id`),
  KEY `idx_order_user_status` (`user_id`,`status`),
  KEY `idx_order_status` (`status`),
  KEY `idx_order_created_at` (`created_at`),
  KEY `idx_order_expires_at` (`expires_at`),
  KEY `idx_order_user_plan_created` (`user_id`,`plan_tier`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `tmp_msg` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `message_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `group_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `group_name` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_id` bigint DEFAULT NULL COMMENT '系统用户ID（关联users.id）',
  `user_qq` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `message_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `content` mediumtext COLLATE utf8mb4_unicode_ci,
  `file_id` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `at_qq` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `reply_to_message_id` bigint DEFAULT NULL,
  `ai_summary` mediumtext COLLATE utf8mb4_unicode_ci,
  `send_time` timestamp NOT NULL,
  `created_at` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `archived` tinyint(1) DEFAULT '0',
  `processed` tinyint(1) DEFAULT '0',
  `is_self_message` bit(1) NOT NULL,
  `self_qq` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `deleted` bit(1) NOT NULL,
  `deleted_at` datetime(6) DEFAULT NULL,
  `deleted_by` bigint DEFAULT NULL,
  `reply_to_content` text COLLATE utf8mb4_unicode_ci,
  `reply_to_nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `forward_content` text COLLATE utf8mb4_unicode_ci,
  `msg_seq` int DEFAULT NULL,
  `raw_msg_time` bigint DEFAULT NULL,
  `server_recv_ms` bigint DEFAULT NULL,
  `mini_app_content` text COLLATE utf8mb4_unicode_ci,
  `media_pending` bit(1) NOT NULL,
  `ai_model` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_sentiment` varchar(16) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_summarized_at` datetime(6) DEFAULT NULL,
  `ai_summary_short` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ai_tags` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_group_time` (`group_id`,`send_time`),
  KEY `idx_user_time` (`user_qq`,`send_time`),
  KEY `idx_file_id` (`file_id`),
  KEY `idx_send_time` (`send_time`),
  KEY `idx_archived` (`archived`),
  KEY `idx_group_server_time` (`group_id`,`server_recv_ms`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_group_msgid` (`group_id`,`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `token_blacklist` (
  `jti` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `expires_at` bigint NOT NULL,
  PRIMARY KEY (`jti`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_credit` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `balance` int NOT NULL,
  `consumption_banned` bit(1) NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `subscription_expires_at` datetime(6) DEFAULT NULL,
  `subscription_tier` enum('FREE','LITE','PRO','PROPLUS','ULTRA','MEGA','SMALL_MONTH_CARD','LARGE_MONTH_CARD','ALL') COLLATE utf8mb4_unicode_ci DEFAULT 'FREE',
  `total_earned` int NOT NULL,
  `total_spent` int NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  `version` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_dpol9cl7eeyvlm51m6ooqohr1` (`user_id`),
  UNIQUE KEY `idx_user_credit_user_id` (`user_id`),
  KEY `idx_user_credit_tier` (`subscription_tier`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_official_bots` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `add_qr_url` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `app_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `app_secret` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `bot_name` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `enabled` bit(1) NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  `previous_bot_name` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `idx_uob_user` (`user_id`),
  KEY `idx_uob_active` (`active`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_qq_bindings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `avatar` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `is_default` bit(1) NOT NULL,
  `nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `qq_number` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `idx_user_qq` (`user_id`,`qq_number`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_qq_number` (`qq_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_settings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `bot_name` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_qq` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `astrbot_api_key` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `llm_api_key` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `llm_base_url` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `llm_model` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `llm_models` text COLLATE utf8mb4_unicode_ci,
  `providers` text COLLATE utf8mb4_unicode_ci,
  `astrbot_persona_id` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_bb50chvocvw03cqqm57cwbdfy` (`user_id`),
  UNIQUE KEY `user_id` (`user_id`),
  KEY `idx_user_qq` (`user_id`),
  KEY `idx_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `users` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `avatar` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `last_login_time` datetime(6) DEFAULT NULL,
  `nickname` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `username` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `token` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `password` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `role` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `token_version` int DEFAULT NULL,
  `email` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_g1hfvy5ylw6anwciru5o2ssdo` (`username`),
  UNIQUE KEY `username` (`username`),
  KEY `idx_nickname` (`nickname`),
  KEY `idx_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

