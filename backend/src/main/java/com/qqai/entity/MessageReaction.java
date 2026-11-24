package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 消息表情回应（QQ `set_msg_emoji_like`）。
 *
 * <p>一个 (message, emoji, user) 一条：网页贴/取消用真实 user_qq；
 * 入站 notice 只给聚合数量，用 {@code user_qq = ""} 存一条 count 汇总。</p>
 */
@Entity
@Table(name = "message_reactions",
        uniqueConstraints = @UniqueConstraint(name = "uk_msg_emoji_user",
                columnNames = {"message_db_id", "emoji_id", "user_qq"}),
        indexes = @Index(name = "idx_reaction_message", columnList = "message_db_id"))
public class MessageReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_db_id", nullable = false)
    private Long messageDbId;

    @Column(name = "emoji_id", nullable = false, length = 32)
    private String emojiId;

    /** 贴表情的 QQ；空字符串表示入站聚合计数（不知道具体是谁）。 */
    @Column(name = "user_qq", nullable = false, length = 32)
    private String userQq = "";

    @Column(name = "reaction_count", nullable = false)
    private int count = 1;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() { updatedAt = LocalDateTime.now(); }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getMessageDbId() { return messageDbId; }
    public void setMessageDbId(Long messageDbId) { this.messageDbId = messageDbId; }
    public String getEmojiId() { return emojiId; }
    public void setEmojiId(String emojiId) { this.emojiId = emojiId; }
    public String getUserQq() { return userQq; }
    public void setUserQq(String userQq) { this.userQq = userQq; }
    public int getCount() { return count; }
    public void setCount(int count) { this.count = count; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
