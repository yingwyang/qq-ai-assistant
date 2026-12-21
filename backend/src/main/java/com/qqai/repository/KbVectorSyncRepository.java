package com.qqai.repository;

import com.qqai.entity.KbVectorSyncTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface KbVectorSyncRepository extends JpaRepository<KbVectorSyncTask, Long> {

    Optional<KbVectorSyncTask> findByMessageId(Long messageId);

    List<KbVectorSyncTask> findTop100ByStatusInAndNextRetryAtLessThanEqualOrderByIdAsc(
            Collection<KbVectorSyncTask.Status> statuses, LocalDateTime now);

    long countByStatusIn(Collection<KbVectorSyncTask.Status> statuses);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(value = """
            INSERT INTO kb_vector_sync
              (message_id, operation, status, model, payload_hash, attempts,
               next_retry_at, last_error, created_at, updated_at)
            VALUES
              (:messageId, :operation, :status, :model, :payloadHash, 0,
               :now, NULL, :now, :now)
            ON DUPLICATE KEY UPDATE
              operation = VALUES(operation),
              status = VALUES(status),
              model = VALUES(model),
              payload_hash = VALUES(payload_hash),
              attempts = 0,
              next_retry_at = VALUES(next_retry_at),
              last_error = NULL,
              updated_at = VALUES(updated_at)
            """, nativeQuery = true)
    int enqueue(@Param("messageId") Long messageId,
                @Param("operation") String operation,
                @Param("status") String status,
                @Param("model") String model,
                @Param("payloadHash") String payloadHash,
                @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("""
            UPDATE KbVectorSyncTask t
            SET t.status = :processing,
                t.updatedAt = :now
            WHERE t.id = :id
              AND t.status IN :allowed
            """)
    int claim(@Param("id") Long id,
              @Param("allowed") Collection<KbVectorSyncTask.Status> allowed,
              @Param("processing") KbVectorSyncTask.Status processing,
              @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("""
            UPDATE KbVectorSyncTask t
            SET t.status = :status,
                t.nextRetryAt = :now,
                t.lastError = NULL,
                t.updatedAt = :now
            WHERE t.messageId = :messageId
            """)
    int markCompleted(@Param("messageId") Long messageId,
                      @Param("status") KbVectorSyncTask.Status status,
                      @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("""
            UPDATE KbVectorSyncTask t
            SET t.status = :failed,
                t.attempts = t.attempts + 1,
                t.nextRetryAt = :nextRetryAt,
                t.lastError = :error,
                t.updatedAt = :now
            WHERE t.messageId = :messageId
            """)
    int markFailed(@Param("messageId") Long messageId,
                   @Param("failed") KbVectorSyncTask.Status failed,
                   @Param("nextRetryAt") LocalDateTime nextRetryAt,
                   @Param("error") String error,
                   @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(value = """
            UPDATE kb_vector_sync
            SET status = CASE WHEN operation = 'DELETE' THEN 'DELETE_PENDING' ELSE 'PENDING' END,
                next_retry_at = :now,
                last_error = CONCAT('recovered stale processing: ', COALESCE(last_error, '')),
                updated_at = :now
            WHERE status = 'PROCESSING' AND updated_at < :cutoff
            """, nativeQuery = true)
    int recoverStaleProcessing(@Param("cutoff") LocalDateTime cutoff,
                               @Param("now") LocalDateTime now);
}
