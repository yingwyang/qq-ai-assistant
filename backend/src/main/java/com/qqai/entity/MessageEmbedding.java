package com.qqai.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * 群消息切片向量（RAG B1）。一条消息可切成多片，{@code (message_id, chunk_index)} 唯一。
 */
@Entity
@Table(name = "message_embedding",
        uniqueConstraints = @UniqueConstraint(name = "uk_msg_chunk", columnNames = {"message_id", "chunk_index"}),
        indexes = {
                @Index(name = "idx_kb_group", columnList = "group_id"),
                @Index(name = "idx_kb_message", columnList = "message_id")
        })
public class MessageEmbedding {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_id", nullable = false)
    private Long messageId;

    @Column(name = "group_id", nullable = false, length = 50)
    private String groupId;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(name = "chunk_text", nullable = false, columnDefinition = "TEXT")
    private String chunkText;

    /** JSON 数组，512 维（bge-small-zh-v1.5）。 */
    @Column(name = "vector", nullable = false, columnDefinition = "TEXT")
    private String vector;

    @Column(name = "model", nullable = false, length = 64)
    private String model;

    @Column(name = "dim", nullable = false)
    private int dim;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getMessageId() { return messageId; }
    public void setMessageId(Long messageId) { this.messageId = messageId; }
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }
    public int getChunkIndex() { return chunkIndex; }
    public void setChunkIndex(int chunkIndex) { this.chunkIndex = chunkIndex; }
    public String getChunkText() { return chunkText; }
    public void setChunkText(String chunkText) { this.chunkText = chunkText; }
    public String getVector() { return vector; }
    public void setVector(String vector) { this.vector = vector; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public int getDim() { return dim; }
    public void setDim(int dim) { this.dim = dim; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
