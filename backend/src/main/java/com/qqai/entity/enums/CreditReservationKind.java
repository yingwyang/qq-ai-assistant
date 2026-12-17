package com.qqai.entity.enums;

/** 本次预授权的计费结论。实际模型用量只影响 PAID 的最终结算金额。 */
public enum CreditReservationKind {
    ADMIN_FREE,
    QUOTA_FREE,
    DAILY_CAP_FREE,
    PAID
}
