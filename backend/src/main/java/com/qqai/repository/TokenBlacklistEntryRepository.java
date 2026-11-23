package com.qqai.repository;

import com.qqai.entity.TokenBlacklistEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface TokenBlacklistEntryRepository extends JpaRepository<TokenBlacklistEntry, String> {

    List<TokenBlacklistEntry> findByExpiresAtAfter(long now);

    @Modifying
    @Query("delete from TokenBlacklistEntry e where e.expiresAt <= :now")
    int deleteExpired(@Param("now") long now);
}
