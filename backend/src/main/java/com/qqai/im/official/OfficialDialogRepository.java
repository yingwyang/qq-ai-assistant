package com.qqai.im.official;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;

interface OfficialDialogRepository extends JpaRepository<OfficialDialog, Long> {
    Optional<OfficialDialog> findByOwnerIdAndAppIdAndPeer(Long ownerId, String appId, String peer);
    Optional<OfficialDialog> findByIdAndOwnerIdAndAppId(Long id, Long ownerId, String appId);
    Page<OfficialDialog> findByOwnerIdAndAppIdOrderByLastActivityDescIdDesc(Long ownerId, String appId, Pageable page);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update OfficialDialog d set d.lastActivity = ?2 where d.id = ?1 and d.lastActivity < ?2")
    void touch(Long id, long time);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update OfficialDialog d set d.autoReply = ?2 where d.id = ?1")
    void setAutoReply(Long id, boolean enabled);
}
