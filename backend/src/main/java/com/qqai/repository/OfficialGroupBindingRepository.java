package com.qqai.repository;

import com.qqai.entity.OfficialGroupBinding;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OfficialGroupBindingRepository extends JpaRepository<OfficialGroupBinding, Long> {
    List<OfficialGroupBinding> findByUserIdAndActiveTrue(Long userId);
    List<OfficialGroupBinding> findByUserIdAndActiveTrueOrderByCreatedAtDesc(Long userId);
    Optional<OfficialGroupBinding> findByGroupOpenidAndMemberOpenidAndActiveTrue(String groupOpenid, String memberOpenid);
    boolean existsByUserIdAndGroupOpenidAndActiveTrue(Long userId, String groupOpenid);
    List<OfficialGroupBinding> findByGroupOpenidInAndActiveTrue(List<String> groupOpenids);
}
