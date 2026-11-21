package com.qqai.repository;

import com.qqai.entity.OfficialBindCode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Optional;

public interface OfficialBindCodeRepository extends JpaRepository<OfficialBindCode, Long> {
    Optional<OfficialBindCode> findFirstByCodeAndUsedFalseAndExpiresAtAfterOrderByCreatedAtDesc(String code, LocalDateTime now);
    void deleteByUserIdAndUsedFalse(Long userId);
}
