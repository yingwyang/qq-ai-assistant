package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/** 官方机器人群成员 openid 与系统用户的绑定。 */
@Entity
@Table(name = "official_group_bindings", uniqueConstraints = {
        @UniqueConstraint(name = "uk_official_group_member", columnNames = {"groupOpenid", "memberOpenid"}),
        @UniqueConstraint(name = "uk_official_user_group", columnNames = {"userId", "groupOpenid"})
}, indexes = @Index(name = "idx_official_binding_user", columnList = "userId"))
public class OfficialGroupBinding {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = 64)
    private String groupOpenid;

    @Column(nullable = false, length = 128)
    private String memberOpenid;

    @Column(nullable = false)
    private boolean active = true;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() { createdAt = LocalDateTime.now(); updatedAt = createdAt; }
    @PreUpdate
    void onUpdate() { updatedAt = LocalDateTime.now(); }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getGroupOpenid() { return groupOpenid; }
    public void setGroupOpenid(String groupOpenid) { this.groupOpenid = groupOpenid; }
    public String getMemberOpenid() { return memberOpenid; }
    public void setMemberOpenid(String memberOpenid) { this.memberOpenid = memberOpenid; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
