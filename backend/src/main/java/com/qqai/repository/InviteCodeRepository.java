package com.qqai.repository;

import com.qqai.entity.InviteCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface InviteCodeRepository extends JpaRepository<InviteCode, Long> {

    Optional<InviteCode> findByCode(String code);

    boolean existsByCode(String code);

    List<InviteCode> findTop100ByOrderByCreatedAtDescIdDesc();

    /**
     * 原子消费一次：只有启用、未过期、次数未用尽时才会 +1。
     *
     * @return 1 成功；0 不可用（已停用/过期/用尽）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update InviteCode c set c.usedCount = c.usedCount + 1 " +
            "where c.id = :id and c.active = true and c.usedCount < c.maxUses " +
            "and (c.expiresAt is null or c.expiresAt > :now)")
    int consume(@Param("id") Long id, @Param("now") LocalDateTime now);
}
