package com.qqai.im.official;

import jakarta.persistence.*;

@Entity
@Table(name = "official_direct_messages", uniqueConstraints =
        @UniqueConstraint(columnNames = {"dialog_id", "outbound", "remote_id"}))
class OfficialDirectMessage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(name = "dialog_id", nullable = false)
    Long dialogId;
    @Column(name = "remote_id", nullable = false)
    String remoteId;
    boolean outbound;
    @Column(columnDefinition = "TEXT")
    String content;
    @Column(columnDefinition = "TEXT")
    String attachments;
    long createdMs;

    protected OfficialDirectMessage() {}

    OfficialDirectMessage(Long dialogId, String remoteId, boolean outbound, String content, String attachments, long time) {
        this.dialogId = dialogId;
        this.remoteId = remoteId;
        this.outbound = outbound;
        this.content = content;
        this.attachments = attachments;
        this.createdMs = time;
    }
}
