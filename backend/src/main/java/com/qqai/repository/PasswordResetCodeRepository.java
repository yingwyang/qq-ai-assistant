package com.qqai.repository;

import com.qqai.entity.PasswordResetCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PasswordResetCodeRepository extends JpaRepository<PasswordResetCode, Long> {

    @Modifying
    @Query("delete from PasswordResetCode c where c.userId = :userId")
    int deleteByUserId(@Param("userId") Long userId);

    Optional<PasswordResetCode> findTopByUserIdOrderByCreatedAtDescIdDesc(Long userId);
}
