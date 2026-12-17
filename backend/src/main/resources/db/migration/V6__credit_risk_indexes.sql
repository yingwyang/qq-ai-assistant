-- 成本风控每日按 status+settled_at 汇总坏账；单用户熔断/查询再带 user_id。只加索引，不改既有账本。
-- 同时记录发起时报价（免费请求的影子成本也留在账本里，settled 后与 actualCost 对照）。
ALTER TABLE credit_reservation ADD COLUMN quoted_cost INT NULL AFTER reserved_amount;
CREATE INDEX idx_credit_reservation_status_settled
    ON credit_reservation (status, settled_at);
CREATE INDEX idx_credit_reservation_user_status_settled
    ON credit_reservation (user_id, status, settled_at);
