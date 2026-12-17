package com.qqai.repository;

import com.qqai.entity.CreditReservation;
import com.qqai.entity.enums.CreditReservationKind;
import com.qqai.entity.enums.CreditReservationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface CreditReservationRepository extends JpaRepository<CreditReservation, Long> {

    Optional<CreditReservation> findByRequestKey(String requestKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM CreditReservation r WHERE r.id = :id")
    Optional<CreditReservation> findByIdWithLock(@Param("id") Long id);

    long countByUserIdAndKindAndStatusAndCreatedAtAfter(
            Long userId, CreditReservationKind kind, CreditReservationStatus status, LocalDateTime after);

    List<CreditReservation> findTop100ByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
            CreditReservationStatus status, LocalDateTime before);

    List<CreditReservation> findByUserIdOrderByCreatedAtDesc(Long userId);
}
