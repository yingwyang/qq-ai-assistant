-- 预授权冻结账本：总余额不因在途请求提前减少，frozen_balance 仅标记其中不可再消费的部分。
ALTER TABLE user_credit ADD COLUMN frozen_balance INT NOT NULL DEFAULT 0;

CREATE TABLE credit_reservation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    request_key VARCHAR(100) NOT NULL,
    user_id BIGINT NOT NULL,
    transaction_type VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL,
    kind VARCHAR(30) NOT NULL,
    reserved_amount INT NOT NULL DEFAULT 0,
    actual_cost INT NULL,
    charged_amount INT NULL,
    balance_after INT NULL,
    model VARCHAR(128) NULL,
    image_count INT NOT NULL DEFAULT 0,
    context_msg_count INT NOT NULL DEFAULT 0,
    result_remark VARCHAR(500) NULL,
    related_id VARCHAR(100) NULL,
    release_reason VARCHAR(300) NULL,
    expires_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NULL,
    settled_at DATETIME(6) NULL,
    released_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_credit_reservation_request_key (request_key),
    KEY idx_credit_reservation_user_status (user_id, status),
    KEY idx_credit_reservation_status_expires (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
