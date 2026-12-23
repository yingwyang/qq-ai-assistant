package com.qqai.im.official;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

interface OfficialDirectMessageRepository extends JpaRepository<OfficialDirectMessage, Long> {
    boolean existsByDialogIdAndOutboundAndRemoteId(Long dialogId, boolean outbound, String remoteId);
    Optional<OfficialDirectMessage> findFirstByDialogIdAndOutboundFalseOrderByCreatedMsDescIdDesc(Long dialogId);
    List<OfficialDirectMessage> findByDialogIdAndIdLessThanOrderByIdDesc(Long id, Long before, Pageable page);
}
