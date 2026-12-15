package com.qqai.repository;

import com.qqai.entity.AiReplyTurn;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AiReplyTurnRepository extends JpaRepository<AiReplyTurn, Long> {

    /** 取某个会话最近的若干轮（倒序，调用方自行反转）。 */
    List<AiReplyTurn> findByScopeTypeAndScopeIdOrderByIdDesc(String scopeType, String scopeId, Pageable pageable);

    /** 裁剪保留条数之外的旧记录。 */
    long deleteByScopeTypeAndScopeIdAndIdLessThanEqual(String scopeType, String scopeId, Long id);
}
