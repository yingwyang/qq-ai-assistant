package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 群聊置顶 - 按 (用户, 群号, 绑定账号) 记录，置顶仅影响该用户自己的侧边栏顺序。
 * owner_qq 是群所属的绑定 QQ（官方群为 AppID），同一个群在不同绑定账号下可以分别置顶。
 */
@Entity
@Table(
    name = "group_pins",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_user_group_owner", columnNames = {"user_id", "group_id", "owner_qq"})
    },
    indexes = {
        @Index(name = "idx_pin_user", columnList = "user_id")
    }
)
public class GroupPin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "group_id", nullable = false, length = 50)
    private String groupId;

    @Column(name = "owner_qq", nullable = false, length = 50)
    private String ownerQq;

    /** 置顶时间，用于多个置顶群之间排序（最近置顶的在最前） */
    @Column(name = "pinned_at", nullable = false)
    private LocalDateTime pinnedAt;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (pinnedAt == null) pinnedAt = now;
        if (createdAt == null) createdAt = now;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }

    public String getOwnerQq() { return ownerQq; }
    public void setOwnerQq(String ownerQq) { this.ownerQq = ownerQq; }

    public LocalDateTime getPinnedAt() { return pinnedAt; }
    public void setPinnedAt(LocalDateTime pinnedAt) { this.pinnedAt = pinnedAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
