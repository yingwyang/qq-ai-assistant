package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 群聊阅读进度实体 - 维护每个 (用户, 群聊) 对的 last_read_time
 * 用于高效计算未读消息数，不对 messages 表做逐行标记。
 */
@Entity
@Table(
    name = "group_read_state",
    uniqueConstraints = {
        @UniqueConstraint(columnNames = {"user_id", "group_id"})
    },
    indexes = {
        @Index(name = "idx_user_group", columnList = "user_id, group_id"),
        @Index(name = "idx_user", columnList = "user_id")
    }
)
public class GroupReadState {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "group_id", nullable = false, length = 50)
    private String groupId;

    @Column(name = "last_read_time")
    private LocalDateTime lastReadTime;

    /** 用户最后看到的这条消息（messages.id），用于在聊天框里画「上次看到这里」 */
    @Column(name = "last_seen_message_id")
    private Long lastSeenMessageId;

    /** 同上，冗余存服务端接收时间，锚点在本地列表里找不到时用于兜底定位 */
    @Column(name = "last_seen_recv_ms")
    private Long lastSeenRecvMs;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    // ---- getters / setters ----
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }

    public LocalDateTime getLastReadTime() { return lastReadTime; }
    public void setLastReadTime(LocalDateTime lastReadTime) { this.lastReadTime = lastReadTime; }

    public Long getLastSeenMessageId() { return lastSeenMessageId; }
    public void setLastSeenMessageId(Long lastSeenMessageId) { this.lastSeenMessageId = lastSeenMessageId; }

    public Long getLastSeenRecvMs() { return lastSeenRecvMs; }
    public void setLastSeenRecvMs(Long lastSeenRecvMs) { this.lastSeenRecvMs = lastSeenRecvMs; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
