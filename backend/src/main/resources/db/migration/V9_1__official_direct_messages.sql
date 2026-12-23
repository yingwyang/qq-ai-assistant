CREATE TABLE official_dialogs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    app_id VARCHAR(64) NOT NULL,
    peer VARCHAR(128) NOT NULL,
    auto_reply BOOLEAN NOT NULL DEFAULT FALSE,
    last_activity BIGINT NOT NULL,
    UNIQUE KEY uk_official_dialog (owner_id, app_id, peer),
    INDEX idx_official_activity (owner_id, app_id, last_activity),
    CONSTRAINT fk_official_owner FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE official_direct_messages (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    dialog_id BIGINT NOT NULL,
    remote_id VARCHAR(255) NOT NULL,
    outbound BOOLEAN NOT NULL,
    content TEXT NOT NULL,
    attachments TEXT NOT NULL,
    created_ms BIGINT NOT NULL,
    UNIQUE KEY uk_official_receipt (dialog_id, outbound, remote_id),
    INDEX idx_official_history (dialog_id, id),
    INDEX idx_official_incoming (dialog_id, outbound, created_ms, id),
    CONSTRAINT fk_official_dialog FOREIGN KEY (dialog_id) REFERENCES official_dialogs(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
