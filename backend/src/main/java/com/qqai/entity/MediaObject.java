package com.qqai.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/** 媒体对象去重索引：同一群 + 同一类型 + 同一内容哈希只保留一份文件。 */
@Entity
@Table(name = "media_objects",
        uniqueConstraints = @UniqueConstraint(name = "uk_media_hash",
                columnNames = {"group_id", "media_type", "content_hash"}),
        indexes = @Index(name = "idx_media_hash", columnList = "content_hash"))
public class MediaObject {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "group_id", nullable = false, length = 128)
    private String groupId;

    @Column(name = "media_type", nullable = false, length = 16)
    private String mediaType;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Column(name = "path", nullable = false, length = 512)
    private String path;

    @Column(name = "file_size")
    private Long fileSize;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = LocalDateTime.now(); }

    public Long getId() { return id; }
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }
    public String getMediaType() { return mediaType; }
    public void setMediaType(String mediaType) { this.mediaType = mediaType; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }
    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }
}
