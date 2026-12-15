package com.qqai.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * AI 自动回复的一轮问答记忆。
 *
 * <p>私聊按「对方 QQ」、群聊按「群号」聚合；只保存机器人真正发出去的问答对，
 * 用来给下一轮提示词提供最近上下文。超过保留条数时按 id 裁剪最旧的记录。</p>
 */
@Entity
@Table(name = "ai_reply_turns", indexes = {
        @Index(name = "idx_ai_reply_scope", columnList = "scope_type,scope_id,id")
})
public class AiReplyTurn {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** PRIVATE / GROUP */
    @Column(name = "scope_type", length = 16, nullable = false)
    private String scopeType;

    /** 私聊为 private_&lt;QQ&gt;，群聊为群号 */
    @Column(name = "scope_id", length = 64, nullable = false)
    private String scopeId;

    @Column(name = "user_qq", length = 20)
    private String userQq;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String question;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String answer;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public AiReplyTurn() {
    }

    public AiReplyTurn(String scopeType, String scopeId, String userQq,
                       String question, String answer, LocalDateTime createdAt) {
        this.scopeType = scopeType;
        this.scopeId = scopeId;
        this.userQq = userQq;
        this.question = question;
        this.answer = answer;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getScopeType() { return scopeType; }
    public void setScopeType(String scopeType) { this.scopeType = scopeType; }

    public String getScopeId() { return scopeId; }
    public void setScopeId(String scopeId) { this.scopeId = scopeId; }

    public String getUserQq() { return userQq; }
    public void setUserQq(String userQq) { this.userQq = userQq; }

    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }

    public String getAnswer() { return answer; }
    public void setAnswer(String answer) { this.answer = answer; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
