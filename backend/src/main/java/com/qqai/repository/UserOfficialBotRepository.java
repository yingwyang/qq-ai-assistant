package com.qqai.repository;

import com.qqai.entity.UserOfficialBot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserOfficialBotRepository extends JpaRepository<UserOfficialBot, Long> {
    Optional<UserOfficialBot> findByUserId(Long userId);
    Optional<UserOfficialBot> findFirstByActiveTrueAndEnabledTrue();
    List<UserOfficialBot> findAllByOrderByUpdatedAtDesc();
}
