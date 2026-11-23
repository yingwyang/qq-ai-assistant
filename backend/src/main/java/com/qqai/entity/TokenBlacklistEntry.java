package com.qqai.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * JWT 黑名单持久化条目（登出即失效）。
 * 只存 jti 与该 token 的过期时刻；过期后由定时任务清理。
 */
@Entity
@Table(name = "token_blacklist")
public class TokenBlacklistEntry {

    @Id
    @Column(length = 64)
    private String jti;

    @Column(name = "expires_at", nullable = false)
    private long expiresAt;

    public TokenBlacklistEntry() {
    }

    public TokenBlacklistEntry(String jti, long expiresAt) {
        this.jti = jti;
        this.expiresAt = expiresAt;
    }

    public String getJti() { return jti; }
    public void setJti(String jti) { this.jti = jti; }
    public long getExpiresAt() { return expiresAt; }
    public void setExpiresAt(long expiresAt) { this.expiresAt = expiresAt; }
}
