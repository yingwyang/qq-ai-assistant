-- P4: vector payloads live in Qdrant. Apply only after the P4 readiness gate and fresh backups.
ALTER TABLE message_embedding DROP COLUMN vector;
