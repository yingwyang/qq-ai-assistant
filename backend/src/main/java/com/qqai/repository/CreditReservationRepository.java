package com.qqai.repository;

import com.qqai.entity.CreditReservation;
import com.qqai.entity.enums.CreditReservationKind;
import com.qqai.entity.enums.CreditReservationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    long countByStatus(CreditReservationStatus status);

    @Query("SELECT COALESCE(SUM(r.reservedAmount), 0) FROM CreditReservation r WHERE r.status = :status")
    Long sumReservedByStatus(@Param("status") CreditReservationStatus status);

    /**
     * 已实现并由平台吸收的超额费用：只统计真实付费请求（PAID），实际成本大于实际扣到的积分。
     * 免费额度、管理员免费是主动赠送，不混入熔断口径。
     */
    @Query("SELECT COALESCE(SUM(r.actualCost - r.chargedAmount), 0) FROM CreditReservation r "
            + "WHERE r.status = :settled AND r.kind = :paid AND r.settledAt >= :since "
            + "AND r.actualCost > r.chargedAmount")
    Long sumAbsorbedSince(@Param("settled") CreditReservationStatus settled,
                          @Param("paid") CreditReservationKind paid,
                          @Param("since") LocalDateTime since);

    @Query("SELECT COALESCE(SUM(r.actualCost - r.chargedAmount), 0) FROM CreditReservation r "
            + "WHERE r.userId = :userId AND r.status = :settled AND r.kind = :paid "
            + "AND r.settledAt >= :since AND r.actualCost > r.chargedAmount")
    Long sumAbsorbedByUserSince(@Param("userId") Long userId,
                                @Param("settled") CreditReservationStatus settled,
                                @Param("paid") CreditReservationKind paid,
                                @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM CreditReservation r WHERE r.status = :settled AND r.kind = :paid "
            + "AND r.settledAt >= :since AND r.actualCost > r.chargedAmount")
    long countAbsorbedSince(@Param("settled") CreditReservationStatus settled,
                            @Param("paid") CreditReservationKind paid,
                            @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM CreditReservation r WHERE r.userId = :userId "
            + "AND r.status = :settled AND r.kind = :paid AND r.settledAt >= :since "
            + "AND r.actualCost > r.chargedAmount")
    long countAbsorbedByUserSince(@Param("userId") Long userId,
                                  @Param("settled") CreditReservationStatus settled,
                                  @Param("paid") CreditReservationKind paid,
                                  @Param("since") LocalDateTime since);

    /** 主动赠送的模型成本（管理员免费/月度免费/每日封顶），用于区分计划内成本与坏账。 */
    @Query("SELECT COALESCE(SUM(r.actualCost), 0) FROM CreditReservation r WHERE r.status = :settled "
            + "AND r.kind <> :paid AND r.settledAt >= :since")
    Long sumSponsoredSince(@Param("settled") CreditReservationStatus settled,
                           @Param("paid") CreditReservationKind paid,
                           @Param("since") LocalDateTime since);

    /** 所有已落账预留按计费口径计算的模型用量成本（实际 token；无实际用量时沿用既有默认估算口径）。 */
    @Query("SELECT COALESCE(SUM(r.actualCost), 0) FROM CreditReservation r WHERE r.status = :settled "
            + "AND r.settledAt >= :since")
    Long sumBillableCostSince(@Param("settled") CreditReservationStatus settled,
                              @Param("since") LocalDateTime since);

    @Query("SELECT r FROM CreditReservation r WHERE r.status = :settled AND r.kind = :paid "
            + "AND r.settledAt >= :from AND r.settledAt < :to AND r.actualCost > r.chargedAmount")
    Page<CreditReservation> findRiskIncidents(@Param("settled") CreditReservationStatus settled,
                                              @Param("paid") CreditReservationKind paid,
                                              @Param("from") LocalDateTime from,
                                              @Param("to") LocalDateTime to,
                                              Pageable pageable);

    @Query("SELECT r FROM CreditReservation r WHERE r.userId = :userId AND r.status = :settled "
            + "AND r.kind = :paid AND r.settledAt >= :from AND r.settledAt < :to "
            + "AND r.actualCost > r.chargedAmount")
    Page<CreditReservation> findRiskIncidentsByUser(@Param("userId") Long userId,
                                                    @Param("settled") CreditReservationStatus settled,
                                                    @Param("paid") CreditReservationKind paid,
                                                    @Param("from") LocalDateTime from,
                                                    @Param("to") LocalDateTime to,
                                                    Pageable pageable);
}
