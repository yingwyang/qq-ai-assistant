package com.qqai.entity.enums;

public enum CreditReservationStatus {
    /** 已占用可用余额，等待模型结果或失败释放。 */
    HOLDING,
    /** 已按实际费用扣款（或确认免费），不可再次结算或释放。 */
    SETTLED,
    /** 未扣款，冻结额已解除。 */
    RELEASED
}
