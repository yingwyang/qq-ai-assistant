package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 用户自己的 QQ 官方机器人配置（B 形态：每个用户一条，当前部署只允许一个 active）。
 * AppSecret 只写不读；接口层掩码返回。
 */
@Entity
@Table(name = "user_official_bots", indexes = {
        @Index(name = "idx_uob_user", columnList = "userId", unique = true),
        @Index(name = "idx_uob_active", columnList = "active")
})
public class UserOfficialBot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = 64)
    private String appId;

    @Column(nullable = false, length = 255)
    private String appSecret;

    @Column(length = 100)
    private String botName;

    /** 上一次的机器人昵称：平台改名后用于把群名里的旧名替换成新名。 */
    @Column(length = 100)
    private String previousBotName;

    @Column(length = 500)
    private String addQrUrl;

    @Column(nullable = false)
    private boolean active = false;

    @Column(nullable = false)
    private boolean enabled = true;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getAppSecret() { return appSecret; }
    public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
    public String getBotName() { return botName; }
    public void setBotName(String botName) { this.botName = botName; }
    public String getPreviousBotName() { return previousBotName; }
    public void setPreviousBotName(String previousBotName) { this.previousBotName = previousBotName; }
    public String getAddQrUrl() { return addQrUrl; }
    public void setAddQrUrl(String addQrUrl) { this.addQrUrl = addQrUrl; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
