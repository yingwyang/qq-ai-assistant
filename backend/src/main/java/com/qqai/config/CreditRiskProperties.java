package com.qqai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * AI 成本风控阈值。只在付费预授权前检查“今日已吸收超额”，不会拦截管理员/配额/每日封顶赠送。
 * 限额 <= 0 表示关闭对应阈值，enabled=false 关闭整个熔断（仍会记账和上报指标）。
 */
@Component
@ConfigurationProperties(prefix = "credits.risk")
public class CreditRiskProperties {

    /** 是否启用熔断判定。 */
    private boolean enabled = true;

    /** 全站每个自然日已吸收超额的上限（积分口径）；<=0 关闭全站阈值。 */
    private long dailyAbsorbedLimit = 1000L;

    /** 单个用户每个自然日已吸收超额的上限；<=0 关闭单用户阈值。 */
    private long userDailyAbsorbedLimit = 200L;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getDailyAbsorbedLimit() { return dailyAbsorbedLimit; }
    public void setDailyAbsorbedLimit(long dailyAbsorbedLimit) { this.dailyAbsorbedLimit = dailyAbsorbedLimit; }
    public long getUserDailyAbsorbedLimit() { return userDailyAbsorbedLimit; }
    public void setUserDailyAbsorbedLimit(long userDailyAbsorbedLimit) { this.userDailyAbsorbedLimit = userDailyAbsorbedLimit; }
}
