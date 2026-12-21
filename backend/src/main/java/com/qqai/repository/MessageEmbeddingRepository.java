package com.qqai.repository;

import com.qqai.entity.MessageEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface MessageEmbeddingRepository extends JpaRepository<MessageEmbedding, Long> {

    List<MessageEmbedding> findByMessageIdOrderByChunkIndexAsc(Long messageId);

    void deleteByMessageId(Long messageId);

    void deleteByGroupId(String groupId);

    long countByGroupId(String groupId);

    long countByMessageId(Long messageId);

    List<MessageEmbedding> findByGroupId(String groupId);

    long countByModelAndDim(String model, int dim);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("DELETE FROM MessageEmbedding e WHERE e.messageId IN :messageIds")
    int deleteByMessageIdIn(@Param("messageIds") Collection<Long> messageIds);

    @Query("SELECT COUNT(e) FROM MessageEmbedding e WHERE e.model <> :model")
    long countByModelNot(@Param("model") String model);

    @Query("SELECT COUNT(e) FROM MessageEmbedding e WHERE e.dim <> :dim")
    long countByDimNot(@Param("dim") int dim);

    /**
     * 返回一行聚合值：
     * stale_total, missing_message, deleted_message, recalled_message, archived_message。
     */
    @Query(value = """
            SELECT
              SUM(CASE WHEN m.id IS NULL OR m.deleted = TRUE OR m.recalled = TRUE OR m.archived = TRUE
                       THEN 1 ELSE 0 END) AS stale_total,
              SUM(CASE WHEN m.id IS NULL THEN 1 ELSE 0 END) AS missing_message,
              SUM(CASE WHEN m.id IS NOT NULL AND m.deleted = TRUE THEN 1 ELSE 0 END) AS deleted_message,
              SUM(CASE WHEN m.id IS NOT NULL AND m.recalled = TRUE THEN 1 ELSE 0 END) AS recalled_message,
              SUM(CASE WHEN m.id IS NOT NULL AND m.archived = TRUE THEN 1 ELSE 0 END) AS archived_message
            FROM message_embedding e
            LEFT JOIN messages m ON m.id = e.message_id
            """, nativeQuery = true)
    List<Object[]> staleBreakdown();

    @Query(value = """
            SELECT DISTINCT e.message_id
            FROM message_embedding e
            LEFT JOIN messages m ON m.id = e.message_id
            WHERE m.id IS NULL OR m.deleted = TRUE OR m.recalled = TRUE OR m.archived = TRUE
            ORDER BY e.message_id
            LIMIT :limit
            """, nativeQuery = true)
    List<Long> findStaleMessageIds(@Param("limit") int limit);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(value = """
            DELETE FROM message_embedding
            WHERE id IN (
              SELECT id FROM (
                SELECT e.id AS id
                FROM message_embedding e
                LEFT JOIN messages m ON m.id = e.message_id
                WHERE m.id IS NULL OR m.deleted = TRUE OR m.recalled = TRUE OR m.archived = TRUE
                ORDER BY e.id
                LIMIT :limit
              ) stale_rows
            )
            """, nativeQuery = true)
    int deleteStaleBatch(@Param("limit") int limit);

    @Query(value = """
            SELECT group_id, COUNT(*) AS chunks
            FROM message_embedding
            GROUP BY group_id
            ORDER BY chunks DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> topGroups(@Param("limit") int limit);

    @Query(value = """
            SELECT m.self_qq, COUNT(*) AS chunks
            FROM message_embedding e
            JOIN messages m ON m.id = e.message_id
            WHERE m.self_qq IS NOT NULL AND m.self_qq <> ''
            GROUP BY m.self_qq
            ORDER BY chunks DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> topAccounts(@Param("limit") int limit);

    @Query(value = """
            SELECT model, dim, COUNT(*) AS chunks
            FROM message_embedding
            GROUP BY model, dim
            ORDER BY chunks DESC
            """, nativeQuery = true)
    List<Object[]> modelDistribution();
}
