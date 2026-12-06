package com.qqai.repository;

import com.qqai.entity.GroupPin;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GroupPinRepository extends JpaRepository<GroupPin, Long> {

    List<GroupPin> findByUserId(Long userId);

    Optional<GroupPin> findByUserIdAndGroupIdAndOwnerQq(Long userId, String groupId, String ownerQq);

    int deleteByUserIdAndGroupIdAndOwnerQq(Long userId, String groupId, String ownerQq);
}
