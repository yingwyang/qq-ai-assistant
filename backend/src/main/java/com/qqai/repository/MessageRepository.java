package com.qqai.repository;

import com.qqai.entity.Message;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface MessageRepository extends JpaRepository<Message, Long>, JpaSpecificationExecutor<Message> {
    
    /**
     * 根据群聊ID查询消息（按服务端接收时间倒序）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findByGroupIdOrderBySendTimeDesc(@Param("groupId") String groupId);
    
    /**
     * 根据群聊ID查询未归档&未被用户删除的消息（按服务端接收时间倒序）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findActiveMessagesByGroupId(@Param("groupId") String groupId);
    
    /**
     * 查询指定时间之前未归档的消息
     */
    List<Message> findBySendTimeBeforeAndArchivedFalse(LocalDateTime sendTime);
    
    /**
     * 查询指定时间之前已归档的消息
     */
    List<Message> findBySendTimeBeforeAndArchivedTrue(LocalDateTime sendTime);
    
    /**
     * 查询未处理的消息
     */
    List<Message> findByProcessedFalse();

    // ===== AI 摘要阶段 2：批量补摘要的候选集与统计 =====
    /** 未处理且未删除的消息（批量投递候选集，具体过滤条件在服务层按参数处理） */
    List<Message> findByProcessedFalseAndDeletedFalse();

    /** 剩余待处理条数 */
    long countByProcessedFalseAndDeletedFalse();

    /** 指定时间之后完成摘要的条数（用于统计"今日已完成"） */
    long countByAiSummarizedAtGreaterThanEqual(LocalDateTime time);

    // ===== AI 摘要阶段 3：群日报的当天消息候选集 =====
    /**
     * 查询某群在 [start, end) 内参与群日报的消息：
     * 未被删除、指定消息类型、内容非空且长度不小于 minLength，按发送时间升序。
     *
     * <p>消息类型以参数传入（而不是在 JPQL 里写枚举字面量），
     * 避免不同 Hibernate 版本对枚举字面量写法的差异。</p>
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq AND m.deleted = false "
            + "AND m.messageType = :messageType AND m.content IS NOT NULL "
            + "AND LENGTH(m.content) >= :minLength "
            + "AND m.sendTime >= :start AND m.sendTime < :end "
            + "ORDER BY m.sendTime ASC, m.id ASC")
    List<Message> findDigestCandidates(@Param("groupId") String groupId,
                                       @Param("selfQq") String selfQq,
                                       @Param("messageType") Message.MessageType messageType,
                                       @Param("minLength") int minLength,
                                       @Param("start") LocalDateTime start,
                                       @Param("end") LocalDateTime end);

    /** 定时日报：某群在某天实际有消息的接收账号（每个账号各自生成摘要）。 */
    @Query("SELECT DISTINCT m.selfQq FROM Message m WHERE m.groupId = :groupId AND m.selfQq IS NOT NULL "
            + "AND m.deleted = false AND m.content IS NOT NULL AND m.content <> '' "
            + "AND m.sendTime >= :start AND m.sendTime < :end ORDER BY m.selfQq")
    List<String> findDigestReceivers(@Param("groupId") String groupId,
                                     @Param("start") LocalDateTime start,
                                     @Param("end") LocalDateTime end);

    /**
     * 查询在 [start, end) 内有消息的群号（定时群日报用来确定「今天有消息的群」）。
     *
     * <p>这里只做粗筛（未被删除 + 有非空内容），更严格的「消息类型 = TEXT、长度 ≥ minLength」
     * 由 {@code GroupDigestService} 按运行时配置处理：粗筛结果偏多只会多投递几条任务，
     * 消费者会以 400「当天没有可摘要的消息」快速确认掉，不会重复消耗大模型额度。</p>
     */
    @Query("SELECT DISTINCT m.groupId FROM Message m WHERE m.deleted = false "
            + "AND m.content IS NOT NULL AND LENGTH(m.content) > 0 "
            + "AND m.sendTime >= :start AND m.sendTime < :end")
    List<String> findGroupIdsWithMessagesBetween(@Param("start") LocalDateTime start,
                                                 @Param("end") LocalDateTime end);
    
    /**
     * 根据消息类型查询
     */
    List<Message> findByMessageType(Message.MessageType messageType);

    /**
     * 根据消息类型分页查询
     */
    Page<Message> findByMessageType(Message.MessageType messageType, Pageable pageable);

    /**
     * 取出尚未记录时长的本地音视频消息（用于启动后补齐历史数据）。
     * 只认 /images/ 开头的本地落盘路径：CQ 码、http 链接、失败占位符都不参与探测。
     */
    @Query("SELECT m FROM Message m WHERE m.mediaDuration IS NULL AND m.deleted = false "
            + "AND m.messageType IN :types AND m.content LIKE '/images/%' ORDER BY m.id DESC")
    List<Message> findMediaMessagesWithoutDuration(@Param("types") List<Message.MessageType> types,
                                                   Pageable pageable);

    /**
     * 查询早于 cutoff 仍处于 mediaPending 的消息（按 id 升序，供排队超时/任务丢失后的补偿重入队）。
     */
    @Query("SELECT m FROM Message m WHERE m.mediaPending = true AND m.createdAt < :cutoff ORDER BY m.id ASC")
    List<Message> findPendingMediaBefore(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);

    /**
     * 根据群号和消息类型列表查询未删除消息（用于右键按类型删除）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.messageType IN :types AND m.deleted = false AND m.archived = false")
    List<Message> findByGroupIdAndMessageTypes(
            @Param("groupId") String groupId,
            @Param("types") List<Message.MessageType> types);
    
    /**
     * 根据文件ID查询
     */
    List<Message> findByFileId(String fileId);
    
    /**
     * 统计群聊消息数量（未归档&未被用户删除）
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false")
    Long countActiveMessagesByGroupId(@Param("groupId") String groupId);

    /**
     * 一次聚合取「多群的有效消息数」（不按 QQ 过滤），返回若干行 {groupId, count}。
     * 用于替代管理端仪表盘对 Top-N 群逐个 COUNT 的 N+1。过滤条件与单群版本一致。
     */
    @Query("SELECT m.groupId, COUNT(m) FROM Message m WHERE m.groupId IN :groupIds "
            + "AND m.archived = false AND m.deleted = false GROUP BY m.groupId")
    List<Object[]> countActiveMessagesByGroupIdsOnly(@Param("groupIds") List<String> groupIds);

    /**
     * 分页查询消息（未归档&未被用户删除）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findMessagesByGroupIdWithLimit(@Param("groupId") String groupId, org.springframework.data.domain.Pageable pageable);

    /** 邻域扩展：按稳定顺序 (sendTime,id) 取锚点之前的有效同群消息，最近的在最前。 */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.deleted = false "
            + "AND m.recalled = false AND m.archived = false AND m.sendTime IS NOT NULL "
            + "AND (m.sendTime < :anchorTime OR (m.sendTime = :anchorTime AND m.id < :anchorId)) "
            + "ORDER BY m.sendTime DESC, m.id DESC")
    List<Message> findValidNeighborsBefore(@Param("groupId") String groupId,
                                           @Param("anchorTime") LocalDateTime anchorTime,
                                           @Param("anchorId") Long anchorId,
                                           Pageable pageable);

    /** 邻域扩展：按稳定顺序 (sendTime,id) 取锚点之后的同群有效消息，最近的在前。 */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.deleted = false "
            + "AND m.recalled = false AND m.archived = false AND m.sendTime IS NOT NULL "
            + "AND (m.sendTime > :anchorTime OR (m.sendTime = :anchorTime AND m.id > :anchorId)) "
            + "ORDER BY m.sendTime ASC, m.id ASC")
    List<Message> findValidNeighborsAfter(@Param("groupId") String groupId,
                                          @Param("anchorTime") LocalDateTime anchorTime,
                                          @Param("anchorId") Long anchorId,
                                          Pageable pageable);

    /** 账号隔离的邻域：只取同一登录账号接收的消息，不能跨 self_qq 补上下文。 */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq AND m.deleted = false "
            + "AND m.recalled = false AND m.archived = false AND m.sendTime IS NOT NULL "
            + "AND (m.sendTime < :anchorTime OR (m.sendTime = :anchorTime AND m.id < :anchorId)) "
            + "ORDER BY m.sendTime DESC, m.id DESC")
    List<Message> findValidNeighborsBeforeBySelfQq(@Param("groupId") String groupId,
                                                   @Param("selfQq") String selfQq,
                                                   @Param("anchorTime") LocalDateTime anchorTime,
                                                   @Param("anchorId") Long anchorId,
                                                   Pageable pageable);

    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq AND m.deleted = false "
            + "AND m.recalled = false AND m.archived = false AND m.sendTime IS NOT NULL "
            + "AND (m.sendTime > :anchorTime OR (m.sendTime = :anchorTime AND m.id > :anchorId)) "
            + "ORDER BY m.sendTime ASC, m.id ASC")
    List<Message> findValidNeighborsAfterBySelfQq(@Param("groupId") String groupId,
                                                  @Param("selfQq") String selfQq,
                                                  @Param("anchorTime") LocalDateTime anchorTime,
                                                  @Param("anchorId") Long anchorId,
                                                  Pageable pageable);

    /** 某群内由指定登录账号接收的全部消息主键，用于向量召回在截断前按账号过滤。 */
    @Query("SELECT m.id FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq")
    List<Long> findIdsByGroupIdAndSelfQq(@Param("groupId") String groupId,
                                         @Param("selfQq") String selfQq);

    /**
     * keyset 分页：按 (serverRecvMs, id) 游标取更早的一页。
     * 相比 OFFSET，深度翻页始终是索引范围扫描 O(log N + k)。
     */
    /** MySQL FULLTEXT(ngram) 搜索：仅关键词、无标签时启用。 */
    @Query(value = "SELECT * FROM messages WHERE group_id = :groupId AND deleted = 0 AND archived = 0 "
            + "AND MATCH(content) AGAINST(:query IN BOOLEAN MODE) "
            + "ORDER BY send_time DESC, id DESC LIMIT :limit", nativeQuery = true)
    List<Message> searchFullText(@Param("groupId") String groupId,
                                 @Param("query") String query,
                                 @Param("limit") int limit);

    /** 账号隔离的关键词倒排检索；同群不同 self_qq 的记录不参与召回。 */
    @Query(value = "SELECT * FROM messages WHERE group_id = :groupId AND self_qq = :selfQq "
            + "AND deleted = 0 AND recalled = 0 AND archived = 0 "
            + "AND MATCH(content) AGAINST(:query IN BOOLEAN MODE) "
            + "ORDER BY send_time DESC, id DESC LIMIT :limit", nativeQuery = true)
    List<Message> searchFullTextBySelfQq(@Param("groupId") String groupId,
                                         @Param("selfQq") String selfQq,
                                         @Param("query") String query,
                                         @Param("limit") int limit);

    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false "
            + "AND m.selfQq IN :selfQqs "
            + "AND (m.serverRecvMs < :beforeMs OR (m.serverRecvMs = :beforeMs AND m.id < :beforeId)) "
            + "ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findBeforeCursor(@Param("groupId") String groupId,
                                   @Param("selfQqs") List<String> selfQqs,
                                   @Param("beforeMs") long beforeMs,
                                   @Param("beforeId") long beforeId,
                                   org.springframework.data.domain.Pageable pageable);

    /**
     * 冷表 keyset：列结构与热表一致（CREATE TABLE ... LIKE），只在热表不足一页时补位。
     * 用原生 SQL 是因为映射到同一实体，改表名即可复用列映射。
     */
    @Query(value = "SELECT * FROM messages_archive WHERE group_id = :groupId AND archived = 0 AND deleted = 0 "
            + "AND self_qq IN (:selfQqs) "
            + "AND (server_recv_ms < :beforeMs OR (server_recv_ms = :beforeMs AND id < :beforeId)) "
            + "ORDER BY server_recv_ms DESC, id DESC LIMIT :limit", nativeQuery = true)
    List<Message> findBeforeCursorArchive(@Param("groupId") String groupId,
                                          @Param("selfQqs") List<String> selfQqs,
                                          @Param("beforeMs") long beforeMs,
                                          @Param("beforeId") long beforeId,
                                          @Param("limit") int limit);

    /**
     * 查询最近对话的群聊（未归档&未被用户删除）
     */
    @Query(value = "SELECT group_id, MAX(group_name) AS groupName FROM messages WHERE archived = false AND deleted = false " +
            "GROUP BY group_id ORDER BY MAX(server_recv_ms) DESC LIMIT 10", nativeQuery = true)
    List<Object[]> findRecentGroups();

    // ==================== 按用户QQ过滤的查询方法 ====================

    /**
     * 根据群聊ID和登录者QQ查询消息（按服务端接收时间倒序）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findByGroupIdAndSelfQqOrderBySendTimeDesc(@Param("groupId") String groupId, @Param("selfQq") String selfQq);

    /**
     * 与 {@link #findByGroupIdAndSelfQqOrderBySendTimeDesc} 同口径，但只取最近 limit 条。
     * 超大群里「整群历史一次性进内存」会 OOM，凡是给前端/LLM 用的列表都要走有界查询。
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findRecentByGroupIdAndSelfQq(@Param("groupId") String groupId,
                                               @Param("selfQq") String selfQq,
                                               org.springframework.data.domain.Pageable pageable);

    /**
     * 根据群聊ID和登录者QQ查询未归档&未被用户删除的消息（分页）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq AND m.archived = false AND m.deleted = false ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findMessagesByGroupIdAndSelfQqWithLimit(@Param("groupId") String groupId, @Param("selfQq") String selfQq, org.springframework.data.domain.Pageable pageable);

    /**
     * 统计群聊消息数量（未归档&未被用户删除，按登录者QQ过滤）
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.selfQq = :selfQq AND m.archived = false AND m.deleted = false")
    Long countActiveMessagesByGroupIdAndSelfQq(@Param("groupId") String groupId, @Param("selfQq") String selfQq);

    /**
     * 查询用户有消息的群聊列表（未被用户删除）
     */
    @Query("SELECT DISTINCT m.groupId FROM Message m WHERE m.selfQq = :selfQq AND m.archived = false AND m.deleted = false")
    List<String> findGroupIdsBySelfQq(@Param("selfQq") String selfQq);

    // ==================== 按多个用户QQ过滤的查询方法 ====================

    /**
     * 根据群聊ID和多个登录者QQ查询消息（按服务端接收时间倒序）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq IN :selfQqList ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findByGroupIdAndSelfQqInOrderBySendTimeDesc(@Param("groupId") String groupId, @Param("selfQqList") List<String> selfQqList);

    /**
     * 与 {@link #findByGroupIdAndSelfQqInOrderBySendTimeDesc} 同口径，但只取最近 limit 条（有界，防 OOM）。
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq IN :selfQqList ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findRecentByGroupIdAndSelfQqIn(@Param("groupId") String groupId,
                                                 @Param("selfQqList") List<String> selfQqList,
                                                 org.springframework.data.domain.Pageable pageable);

    /**
     * 根据群聊ID和多个登录者QQ查询未归档&未被用户删除的消息（分页）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq IN :selfQqList AND m.archived = false AND m.deleted = false ORDER BY m.serverRecvMs DESC, m.id DESC")
    List<Message> findMessagesByGroupIdAndSelfQqInWithLimit(@Param("groupId") String groupId, @Param("selfQqList") List<String> selfQqList, org.springframework.data.domain.Pageable pageable);

    /**
     * 统计群聊消息数量（按多个登录者QQ过滤，同时排除已用户删除）
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.selfQq IN :selfQqList AND m.archived = false AND m.deleted = false")
    Long countActiveMessagesByGroupIdAndSelfQqIn(@Param("groupId") String groupId, @Param("selfQqList") List<String> selfQqList);

    /**
     * 一次聚合取「多群的有效消息数」，返回若干行 {groupId, count}。
     * 用于替代逐群调用 countActiveMessagesByGroupIdAndSelfQqIn 造成的 N+1
     * （用户群多时，仪表盘原本要按 群数 × 2 次查库）。过滤条件与单群版本完全一致。
     */
    @Query("SELECT m.groupId, COUNT(m) FROM Message m WHERE m.groupId IN :groupIds "
            + "AND m.selfQq IN :selfQqList AND m.archived = false AND m.deleted = false "
            + "GROUP BY m.groupId")
    List<Object[]> countActiveMessagesByGroupIds(@Param("groupIds") List<String> groupIds,
                                                 @Param("selfQqList") List<String> selfQqList);

    /**
     * 根据消息ID判断消息是否存在
     * @deprecated QQ message_id 仅在群内唯一,跨群会重复;请使用 {@link #existsByMessageIdAndGroupId(String, String)}
     */
    @Deprecated
    boolean existsByMessageId(String messageId);

    /**
     * 按 (群, QQ消息ID) 判断消息是否已存在。
     * NapCat 的 message_id 只在同一账号+群内唯一,跨群可能重复,
     * 因此去重必须以 groupId + messageId 组合为准。
     */
    boolean existsByMessageIdAndGroupId(String messageId, String groupId);

    /**
     * 根据 QQ 消息 ID 查询消息
     * @deprecated QQ message_id 仅在群内唯一，跨群会重复，可能返回多行；
     *             请使用 {@link #findFirstByGroupIdAndMessageId(String, String)}
     */
    @Deprecated
    java.util.Optional<Message> findByMessageId(String messageId);

    /**
     * 按 (群, QQ消息ID) 精确查询消息（引用解析用）。
     * message_id 只在群内唯一，必须带 groupId 才能保证唯一结果。
     */
    java.util.Optional<Message> findFirstByGroupIdAndMessageId(String groupId, String messageId);

    /**
     * 查询内容中包含指定路径的消息（用于文件删除后同步软删除消息）
     */
    @Query("SELECT m FROM Message m WHERE m.content LIKE %:path1% OR m.content LIKE %:path2%")
    List<Message> findByContentContainingPath(@Param("path1") String path1, @Param("path2") String path2);

    /**
     * 与 {@link #findByContentContainingPath} 同义，但先用 groupId 把范围收窄到单个群。
     *
     * <p>清理媒体时会「每删一个文件调一次」；不带群号过滤就是每删一个文件全表 LIKE 扫一遍，
     * 批量清理 N 个文件 = N 次全表扫描。带 groupId 后可用 idx_group_time 的群号前缀，
     * 只扫该群消息。</p>
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId "
            + "AND (m.content LIKE %:path1% OR m.content LIKE %:path2%)")
    List<Message> findByGroupIdAndContentContainingPath(@Param("groupId") String groupId,
                                                        @Param("path1") String path1,
                                                        @Param("path2") String path2);

    /**
     * 统计消息最多的QQ账号（取前10）
     */
    @Query(value = "SELECT user_qq, MAX(user_nickname) AS nickname, COUNT(*) AS cnt FROM messages WHERE archived = false " +
            "GROUP BY user_qq ORDER BY cnt DESC LIMIT 10", nativeQuery = true)
    List<Object[]> findTopQQByMessageCount();

    /**
     * 按「接收消息的机器人 QQ」（self_qq）统计区间内消息量。
     *
     * <p>仪表盘的「活跃 QQ 账号排行」要反映的是**我们自己的绑定账号各收了多少消息**，
     * 而不是群里谁最话痨（那是 user_qq）。两者含义完全不同，之前的实现取错了列。
     */
    @Query("SELECT m.selfQq, COUNT(m) FROM Message m "
            + "WHERE m.sendTime >= :start AND m.sendTime < :end AND m.archived = false AND m.deleted = false "
            + "AND m.selfQq IS NOT NULL AND m.selfQq <> '' "
            + "GROUP BY m.selfQq ORDER BY COUNT(m) DESC")
    List<Object[]> findTopSelfQqBetween(@Param("start") LocalDateTime start,
                                        @Param("end") LocalDateTime end,
                                        org.springframework.data.domain.Pageable pageable);

    /** 全量口径的绑定账号接收量排行 */
    @Query("SELECT m.selfQq, COUNT(m) FROM Message m "
            + "WHERE m.archived = false AND m.deleted = false "
            + "AND m.selfQq IS NOT NULL AND m.selfQq <> '' "
            + "GROUP BY m.selfQq ORDER BY COUNT(m) DESC")
    List<Object[]> findTopSelfQqAll(org.springframework.data.domain.Pageable pageable);

    /**
     * 获取指定 ID 之后的新消息（增量拉取，同时排除已被用户删除）
     */
    @Query("SELECT m FROM Message m WHERE m.groupId = :groupId AND m.selfQq IN :selfQqList AND m.archived = false AND m.deleted = false AND m.id > :afterId ORDER BY m.serverRecvMs ASC, m.id ASC")
    List<Message> findNewMessagesAfterId(@Param("groupId") String groupId, @Param("selfQqList") List<String> selfQqList, @Param("afterId") Long afterId);

    /**
     * 统计指定时间范围内的消息数量
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.sendTime >= :start AND m.sendTime < :end")
    Long countBySendTimeBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /**
     * 按消息类型统计数量
     */
    @Query("SELECT m.messageType, COUNT(m) FROM Message m GROUP BY m.messageType")
    List<Object[]> countByMessageType();

    // ===== 数据概览的时间范围支持（7/30/90 天） =====

    /**
     * 指定时间范围内的群聊消息排行：
     * 返回 [groupId, groupName, count]，按消息数倒序（调用方用 Pageable 限制条数）
     */
    @Query("SELECT m.groupId, MAX(m.groupName), COUNT(m) FROM Message m "
            + "WHERE m.sendTime >= :start AND m.sendTime < :end AND m.archived = false AND m.deleted = false "
            + "GROUP BY m.groupId ORDER BY COUNT(m) DESC")
    List<Object[]> findGroupRankingBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                           org.springframework.data.domain.Pageable pageable);

    /**
     * 指定时间范围内的发言用户排行：[userQq, nickname, count]
     */
    @Query("SELECT m.userQq, MAX(m.userNickname), COUNT(m) FROM Message m "
            + "WHERE m.sendTime >= :start AND m.sendTime < :end AND m.archived = false AND m.deleted = false "
            + "GROUP BY m.userQq ORDER BY COUNT(m) DESC")
    List<Object[]> findTopQQBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                    org.springframework.data.domain.Pageable pageable);

    /**
     * 指定时间范围内的消息类型分布：[messageType, count]
     */
    @Query("SELECT m.messageType, COUNT(m) FROM Message m "
            + "WHERE m.sendTime >= :start AND m.sendTime < :end GROUP BY m.messageType")
    List<Object[]> countByMessageTypeBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /**
     * 指定时间范围内的「按小时」分布（把区间内所有消息按小时聚合）：[hour, count]
     */
    @Query(value = "SELECT HOUR(send_time) AS hour, COUNT(*) AS cnt FROM messages "
            + "WHERE send_time >= :start AND send_time < :end GROUP BY HOUR(send_time) ORDER BY hour",
            nativeQuery = true)
    List<Object[]> countByHourBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /**
     * 统计群聊未读消息数量（未归档&未被用户删除）
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false")
    Long countUnreadMessages(@Param("groupId") String groupId);

    /**
     * 统计群聊未读消息数量（指定服务端接收毫秒时间之后，且未被用户删除）
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.serverRecvMs > :sinceMs AND m.archived = false AND m.deleted = false")
    Long countUnreadMessagesSince(@Param("groupId") String groupId, @Param("sinceMs") Long sinceMs);

    /**
     * 统计「上次看到」锚点之后的未读条数；selfQq 非空时只算该接收账号的消息。
     * 用 server_recv_ms 走 idx_group_server_time，避免按 id 范围扫全表。
     */
    @Query("SELECT COUNT(m) FROM Message m WHERE m.groupId = :groupId AND m.serverRecvMs > :sinceMs "
            + "AND (:selfQq IS NULL OR m.selfQq = :selfQq) AND m.archived = false AND m.deleted = false")
    Long countUnreadSinceForAccount(@Param("groupId") String groupId,
                                    @Param("sinceMs") Long sinceMs,
                                    @Param("selfQq") String selfQq);

    /**
     * 统计指定时间范围内活跃用户数（按 userQq 去重）
     */
    @Query("SELECT COUNT(DISTINCT m.userQq) FROM Message m WHERE m.sendTime >= :start AND m.sendTime < :end AND m.userQq IS NOT NULL")
    Long countActiveUsersBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /**
     * 按小时统计指定日期的消息数量（用于热力图）
     */
    @Query(value = "SELECT HOUR(send_time) AS hour, COUNT(*) AS cnt FROM messages WHERE DATE(send_time) = :date " +
            "GROUP BY HOUR(send_time) ORDER BY hour", nativeQuery = true)
    List<Object[]> countByHour(@Param("date") java.time.LocalDate date);

    /**
     * 查询群聊最新服务端接收毫秒时间（排除已归档&已被用户删除）
     */
    @Query("SELECT MAX(m.serverRecvMs) FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false")
    Long findLastMessageTime(@Param("groupId") String groupId);

    /**
     * 查询群聊最后一条消息的数据库自增 ID（「上次看到这里」锚点；不含已归档/已删除）
     */
    @Query("SELECT MAX(m.id) FROM Message m WHERE m.groupId = :groupId AND m.archived = false AND m.deleted = false")
    Long findMaxIdByGroupId(@Param("groupId") String groupId);

    /**
     * 批量查询多个群聊的最新服务端接收毫秒时间（排除已归档&已被用户删除）
     */
    @Query("SELECT m.groupId, MAX(m.serverRecvMs) FROM Message m WHERE m.groupId IN :groupIds AND m.archived = false AND m.deleted = false GROUP BY m.groupId")
    List<Object[]> findLastMessageTimes(@Param("groupIds") List<String> groupIds);

    /**
     * 查询群聊中所有去重发送者的 QQ 号与昵称（用于 @消息昵称解析）
     */
    @Query("SELECT DISTINCT m.userQq, m.userNickname FROM Message m WHERE m.groupId = :groupId AND m.userQq IS NOT NULL AND m.userNickname IS NOT NULL AND m.userNickname <> '' AND m.deleted = false")
    List<Object[]> findDistinctSendersByGroupId(@Param("groupId") String groupId);

    /**
     * 查询群聊中包含 @CQ 码的消息内容（用于发现被 @ 但未发过消息的成员）
     */
    @Query("SELECT DISTINCT m.content FROM Message m WHERE m.groupId = :groupId AND m.content LIKE '%[CQ:at%' AND m.deleted = false")
    List<String> findAtContentsByGroupId(@Param("groupId") String groupId);

    /**
     * 批量统计多个群聊的最后消息时间和未读数（替代 per-group 的 N+1 循环）。
     * unread_count 规则：如果该群用户没有 last_read_time（即 s.group_id IS NULL），则返回 0，
     * 只有存在 last_read_time 时，才统计 server_recv_ms > last_read_epoch 的消息条数。
     */
    @Query(value = """
        SELECT
          g.group_id,
          COALESCE(MAX(m.server_recv_ms), 0) AS last_recv_ms,
          CASE
            WHEN MAX(s.last_read_epoch) IS NULL THEN 0
            ELSE SUM(CASE WHEN m.server_recv_ms > COALESCE(s.last_read_epoch, 0) THEN 1 ELSE 0 END)
          END AS unread_count
        FROM chat_groups g
        LEFT JOIN messages m
          ON m.group_id = g.group_id AND m.archived=false AND m.deleted=false
        LEFT JOIN (
          SELECT group_id, CAST(UNIX_TIMESTAMP(last_read_time)*1000 AS SIGNED) AS last_read_epoch
          FROM group_read_state WHERE user_id = :userId
        ) s ON s.group_id = g.group_id
        WHERE g.group_id IN :groupIds AND g.active=true
        GROUP BY g.group_id
        """, nativeQuery = true)
    List<Object[]> recentGroupStats(@Param("userId") Long userId, @Param("groupIds") List<String> groupIds);

    // ==================== 用户级 Dashboard 按多个 selfQq 过滤的统计方法 ====================

    /**
     * 统计当前用户 QQ 账号下的消息总数
     */
    long countBySelfQqIn(List<String> selfQqs);

    /**
     * 防御性包装：空列表时直接返回 0，避免生成空 IN 子句
     */
    default long safeCountBySelfQqIn(List<String> selfQqs) {
        if (selfQqs == null || selfQqs.isEmpty()) return 0L;
        return countBySelfQqIn(selfQqs);
    }

    /**
     * 统计指定时间范围内、当前用户 QQ 账号下的消息数量
     */
    long countBySendTimeBetweenAndSelfQqIn(LocalDateTime start, LocalDateTime end, List<String> selfQqs);

    /**
     * 防御性包装：空列表时直接返回 0，避免生成空 IN 子句
     */
    default long safeCountBySendTimeBetweenAndSelfQqIn(LocalDateTime start, LocalDateTime end, List<String> selfQqs) {
        if (selfQqs == null || selfQqs.isEmpty()) return 0L;
        return countBySendTimeBetweenAndSelfQqIn(start, end, selfQqs);
    }

    /**
     * 按消息类型统计数量（按多个登录者QQ过滤）
     */
    @Query("SELECT m.messageType, COUNT(m) FROM Message m WHERE m.selfQq IN :selfQqs GROUP BY m.messageType")
    List<Object[]> countByMessageTypeAndSelfQqIn(@Param("selfQqs") List<String> selfQqs);

    /**
     * 防御性包装：空列表时直接返回空集合
     */
    default List<Object[]> safeCountByMessageTypeAndSelfQqIn(List<String> selfQqs) {
        if (selfQqs == null || selfQqs.isEmpty()) return java.util.Collections.emptyList();
        List<Object[]> result = countByMessageTypeAndSelfQqIn(selfQqs);
        return result != null ? result : java.util.Collections.emptyList();
    }

    /**
     * 按小时统计指定日期的消息数量（按多个登录者QQ过滤，热力图）
     */
    @Query(value = "SELECT HOUR(m.send_time) AS hour, COUNT(*) AS cnt FROM messages m " +
            "WHERE DATE(m.send_time) = DATE(:today) AND m.self_qq IN (:selfQqs) " +
            "GROUP BY HOUR(m.send_time) ORDER BY hour", nativeQuery = true)
    List<Object[]> countByHourAndSelfQqIn(@Param("today") LocalDateTime today, @Param("selfQqs") List<String> selfQqs);

    /**
     * 防御性包装
     */
    default List<Object[]> safeCountByHourAndSelfQqIn(LocalDateTime today, List<String> selfQqs) {
        if (selfQqs == null || selfQqs.isEmpty()) return java.util.Collections.emptyList();
        List<Object[]> result = countByHourAndSelfQqIn(today, selfQqs);
        return result != null ? result : java.util.Collections.emptyList();
    }

    /**
     * 统计消息最多的 QQ 账号（按多个登录者QQ过滤，分页取前N）
     */
    @Query("SELECT m.userQq, MAX(m.userNickname) AS nickname, COUNT(m) AS cnt FROM Message m " +
            "WHERE m.archived = false AND m.selfQq IN :selfQqs GROUP BY m.userQq ORDER BY cnt DESC")
    List<Object[]> findTopQQByMessageCountAndSelfQqIn(@Param("selfQqs") List<String> selfQqs, Pageable pageable);

    /**
     * 防御性包装
     */
    default List<Object[]> safeFindTopQQByMessageCountAndSelfQqIn(List<String> selfQqs, Pageable pageable) {
        if (selfQqs == null || selfQqs.isEmpty()) return java.util.Collections.emptyList();
        List<Object[]> result = findTopQQByMessageCountAndSelfQqIn(selfQqs, pageable);
        return result != null ? result : java.util.Collections.emptyList();
    }

    /**
     * 查询当前用户 QQ 账号下有消息的去重群聊列表（未归档&未被用户删除）
     */
    @Query("SELECT DISTINCT m.groupId FROM Message m WHERE m.selfQq IN :selfQqs AND m.archived = false AND m.deleted = false")
    List<String> findGroupIdsBySelfQqIn(@Param("selfQqs") List<String> selfQqs);

    /**
     * 防御性包装
     */
    default List<String> safeFindGroupIdsBySelfQqIn(List<String> selfQqs) {
        if (selfQqs == null || selfQqs.isEmpty()) return java.util.Collections.emptyList();
        List<String> result = findGroupIdsBySelfQqIn(selfQqs);
        return result != null ? result : java.util.Collections.emptyList();
    }

    /**
     * 防御性包装 countActiveMessagesByGroupIdAndSelfQqIn
     */
    default Long safeCountActiveMessagesByGroupIdAndSelfQqIn(String groupId, List<String> selfQqList) {
        if (selfQqList == null || selfQqList.isEmpty()) return 0L;
        Long result = countActiveMessagesByGroupIdAndSelfQqIn(groupId, selfQqList);
        return result != null ? result : 0L;
    }

    /**
     * 根据多个群号删除消息
     */
    @Modifying
    @Query("DELETE FROM Message m WHERE m.groupId IN :groupIds")
    void deleteByGroupIdIn(@Param("groupIds") List<String> groupIds);

    /**
     * 根据多个群号查找消息（用于级联删除前提取文件引用）
     */
    List<Message> findByGroupIdIn(List<String> groupIds);

    /** RAG 补索引：按群 + 时间范围取「尚未索引」的文本消息主键（倒序，排除删除/撤回/归档/媒体）。 */
    @Query(value = "SELECT m.id FROM messages m WHERE m.group_id = :groupId AND m.deleted = 0 "
            + "AND m.recalled = 0 AND m.archived = 0 AND m.message_type IN ('TEXT','AT','REPLY','APP') "
            + "AND m.content NOT LIKE '/images/%' AND m.content NOT LIKE '/uploads/%' "
            + "AND m.content NOT LIKE 'http%' AND CHAR_LENGTH(TRIM(REGEXP_REPLACE(m.content, '\\\\[CQ:[^]]*\\\\]', ' '))) >= 2 AND NOT EXISTS "
            + "(SELECT 1 FROM message_embedding e WHERE e.message_id = m.id) "
            + "AND m.send_time BETWEEN :start AND :end ORDER BY m.send_time DESC LIMIT :limit",
            nativeQuery = true)
    List<Long> findIdsForKbIndex(@Param("groupId") String groupId,
                                 @Param("start") java.time.LocalDateTime start,
                                 @Param("end") java.time.LocalDateTime end,
                                 @Param("limit") int limit);

    /** RAG 状态：该群尚未建索引的有效文本消息数。 */
    @Query(value = "SELECT COUNT(*) FROM messages m WHERE m.group_id = :groupId AND m.deleted = 0 "
            + "AND m.recalled = 0 AND m.archived = 0 AND m.message_type IN ('TEXT','AT','REPLY','APP') "
            + "AND m.content NOT LIKE '/images/%' AND m.content NOT LIKE '/uploads/%' "
            + "AND m.content NOT LIKE 'http%' AND CHAR_LENGTH(TRIM(REGEXP_REPLACE(m.content, '\\\\[CQ:[^]]*\\\\]', ' '))) >= 2 AND NOT EXISTS "
            + "(SELECT 1 FROM message_embedding e WHERE e.message_id = m.id)", nativeQuery = true)
    long countKbPending(@Param("groupId") String groupId);

    /** RAG 状态：该群可索引的有效文本消息总数。 */
    @Query(value = "SELECT COUNT(*) FROM messages m WHERE m.group_id = :groupId AND m.deleted = 0 "
            + "AND m.recalled = 0 AND m.archived = 0 AND m.message_type IN ('TEXT','AT','REPLY','APP') "
            + "AND m.content NOT LIKE '/images/%' AND m.content NOT LIKE '/uploads/%' "
            + "AND m.content NOT LIKE 'http%' AND CHAR_LENGTH(TRIM(REGEXP_REPLACE(m.content, '\\\\[CQ:[^]]*\\\\]', ' '))) >= 2", nativeQuery = true)
    long countKbEligible(@Param("groupId") String groupId);
}
