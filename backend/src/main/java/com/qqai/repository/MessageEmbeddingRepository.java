package com.qqai.repository;

import com.qqai.entity.MessageEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MessageEmbeddingRepository extends JpaRepository<MessageEmbedding, Long> {

    List<MessageEmbedding> findByMessageIdOrderByChunkIndexAsc(Long messageId);

    void deleteByMessageId(Long messageId);

    void deleteByGroupId(String groupId);

    long countByGroupId(String groupId);

    long countByMessageId(Long messageId);

    List<MessageEmbedding> findByGroupId(String groupId);
}
