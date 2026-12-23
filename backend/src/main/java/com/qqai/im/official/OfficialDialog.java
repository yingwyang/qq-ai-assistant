package com.qqai.im.official;

import jakarta.persistence.*;

@Entity
@Table(name = "official_dialogs", uniqueConstraints = @UniqueConstraint(columnNames = {"owner_id", "app_id", "peer"}))
class OfficialDialog {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(name = "owner_id", nullable = false)
    Long ownerId;
    @Column(name = "app_id", nullable = false, length = 64)
    String appId;
    @Column(nullable = false, length = 128)
    String peer;
    boolean autoReply;
    long lastActivity;

    protected OfficialDialog() {}

    OfficialDialog(Long ownerId, String appId, String peer, long time) {
        this.ownerId = ownerId;
        this.appId = appId;
        this.peer = peer;
        this.lastActivity = time;
    }
}
