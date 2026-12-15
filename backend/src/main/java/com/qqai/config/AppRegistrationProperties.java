package com.qqai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.registration")
public class AppRegistrationProperties {

    private boolean enabled = true;
    private int rateLimitPerIp = 5;
    private int rateLimitWindowMinutes = 1;
    /** 注册是否必须携带有效邀请码；默认 false，保持原有开放注册行为。 */
    private boolean requireInvite = false;

    public boolean isRequireInvite() {
        return requireInvite;
    }

    public void setRequireInvite(boolean requireInvite) {
        this.requireInvite = requireInvite;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getRateLimitPerIp() {
        return rateLimitPerIp;
    }

    public void setRateLimitPerIp(int rateLimitPerIp) {
        this.rateLimitPerIp = rateLimitPerIp;
    }

    public int getRateLimitWindowMinutes() {
        return rateLimitWindowMinutes;
    }

    public void setRateLimitWindowMinutes(int rateLimitWindowMinutes) {
        this.rateLimitWindowMinutes = rateLimitWindowMinutes;
    }
}
