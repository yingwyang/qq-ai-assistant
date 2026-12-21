package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.entity.Group;
import com.qqai.exception.BizException;
import com.qqai.entity.GroupPin;
import com.qqai.repository.GroupRepository;
import com.qqai.repository.MessageRepository;
import com.qqai.dto.webhook.AiAnalysisPayload;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.File;

@Service
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);
    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Autowired
    private MessageRepository messageRepository;

    /** 冷表补位；测试里用 new MessageService() 构造时为 null，逻辑自动退化为只读热表 */
    @Autowired(required = false)
    private MessageColdArchiveService coldArchiveService;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private com.qqai.repository.GroupReadStateRepository groupReadStateRepository;

    /** 群置顶；纯单测里可能没注入，逻辑退化为只按时间排序 */
    @Autowired(required = false)
    private GroupPinService groupPinService;

    /** 侧边栏群列表快照；未注入（单测）或不可用时回退实时聚合。 */
    @Autowired(required = false)
    private RecentGroupStatsService recentGroupStatsService;

    @Autowired
    private AstrBotService astrBotService;

    @Autowired
    private MessageArchiveService messageArchiveService;

    @Autowired
    private MessageBroadcastService messageBroadcastService;

    @Autowired
    private com.qqai.capability.im.ImGateway imGateway;

    @Autowired
    private MessageQueueService messageQueueService;

    @Autowired(required = false)
    private com.qqai.kb.KbIndexService kbIndexService;

    @Autowired(required = false)
    private com.qqai.kb.KbVectorSyncService kbVectorSyncService;

    /** 生产环境用它原子写入消息与 Outbox；纯单测未注入时退回直接保存。 */
    @Autowired(required = false)
    private MessageVectorPersistenceService messageVectorPersistenceService;

    @Value("${file.storage.local-path:./uploads/images}")
    private String localStoragePath;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public Message saveMessage(Message message) {
        // 幂等去重：QQ message_id 仅在群内唯一，按 (群, 消息ID) 判重，冲突直接跳过，
        // 避免跨群重复 id 触发 uk_group_msgid 约束导致消息静默丢失
        if (message.getId() == null
                && message.getMessageId() != null && !message.getMessageId().isBlank()
                && message.getGroupId() != null
                && existsByMessageIdAndGroupId(message.getMessageId(), message.getGroupId())) {
            log.debug("消息已存在，跳过入库 groupId={} messageId={}", message.getGroupId(), message.getMessageId());
            return message;
        }
        if (message.getSendTime() == null) {
            message.setSendTime(LocalDateTime.now());
        }
        if (message.getServerRecvMs() == null) {
            message.setServerRecvMs(System.currentTimeMillis());
        }
        message.setProcessed(false);
        message.setArchived(false);
        Message savedMessage;
        try {
            savedMessage = messageVectorPersistenceService != null
                    ? messageVectorPersistenceService.saveAndEnqueue(message)
                    : messageRepository.save(message);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // 并发下两个线程可能同时通过上面的预检，随后撞 uk_group_msgid 唯一约束。
            // 这种情况等价于“已存在”，按幂等处理，不能把异常抛给 webhook 调用方。
            if (message.getMessageId() != null && message.getGroupId() != null) {
                log.debug("消息唯一约束冲突，按重复跳过 groupId={} messageId={}",
                        message.getGroupId(), message.getMessageId());
                return message;
            }
            throw e;
        }
        messageBroadcastService.broadcastNewMessage(savedMessage);
        // RAG B1：入库后异步向量索引（失败不影响入库；kb.enabled=false 时消费者跳过）
        try {
            if (messageVectorPersistenceService == null && kbIndexService != null && kbIndexService.isEnabled()) {
                messageQueueService.sendKbIndex(new com.qqai.dto.kb.KbIndexPayload(savedMessage.getId()));
            }
        } catch (Exception e) {
            log.warn("投递向量索引任务失败 messageId={}: {}", savedMessage.getId(), e.getMessage());
        }
        // 注意：自 2026-09-16 起，消息入库不再自动投递 AI 分析任务。
        // 原实现是"每条消息入库 → ai.analysis.queue → 调一次 LLM"，群活跃时队列长期积压
        // （实测单队列积压 149 条待分析），持续消耗模型额度，故移除该自动链路。
        // 摘要改为按需生成：
        //   1) 批量：管理员调用 POST /api/messages/process（对应 processAllUnprocessedMessages）
        //   2) 单条：手动触发分析接口
        // 消费者与队列保留不变，手动作业照常消费。详见 doc/AI_SUMMARY_TROUBLESHOOTING.md
        return savedMessage;
    }

    /**
     * @deprecated QQ message_id 仅在群内唯一,跨群会重复,请使用 {@link #existsByMessageIdAndGroupId(String, String)}
     */
    @Deprecated
    public boolean existsByMessageId(String messageId) {
        return messageRepository.existsByMessageId(messageId);
    }

    /**
     * 按 (群, QQ消息ID) 判断消息是否已存在(去重基准)
     */
    public boolean existsByMessageIdAndGroupId(String messageId, String groupId) {
        return messageRepository.existsByMessageIdAndGroupId(messageId, groupId);
    }

    /**
     * @deprecated QQ message_id 仅在群内唯一，跨群会重复；请用
     *             {@link #findByGroupIdAndMessageId(String, String)} 避免多行结果抛异常。
     */
    @Deprecated
    public Optional<Message> findByMessageId(String messageId) {
        return messageRepository.findByMessageId(messageId);
    }

    /** 按 (群, QQ消息ID) 查询；跨群重复 ID 也不会抛 NonUniqueResult。 */
    public Optional<Message> findByGroupIdAndMessageId(String groupId, String messageId) {
        if (groupId == null || groupId.isBlank() || messageId == null || messageId.isBlank()) {
            return Optional.empty();
        }
        return messageRepository.findFirstByGroupIdAndMessageId(groupId, messageId);
    }

    public List<Message> findByFileId(String fileId) {
        return messageRepository.findByFileId(fileId);
    }

    @Deprecated
    @Async
    public void processMessageAsync(Long messageId) {
        Optional<Message> messageOpt = messageRepository.findById(messageId);
        if (messageOpt.isEmpty()) {
            return;
        }
        Message message = messageOpt.get();
        try {
            String summary = astrBotService.summarizeMessage(message.getContent());
            message.setAiSummary(summary);
            message.setProcessed(true);
            Message updated = messageRepository.save(message);
            messageBroadcastService.broadcastMessageUpdate(updated);
        } catch (Exception e) {
            log.error("异步处理消息失败, id={}: {}", messageId, e.getMessage());
        }
    }

    public void processMessage(Message message) {
        processMessageAsync(message.getId());
    }

    public List<Message> getMessagesByGroupId(String groupId) {
        return messageRepository.findByGroupIdOrderBySendTimeDesc(groupId);
    }

    /** 单次取群消息的默认条数 / 硬上限：超大群整群历史一次性进内存会 OOM */
    public static final int DEFAULT_GROUP_MESSAGE_FETCH = 200;
    public static final int MAX_GROUP_MESSAGE_FETCH = 500;

    /** 只取最近 limit 条（不排除已归档/已删除，口径与 getMessagesByGroupIdAndUser 一致） */
    public List<Message> getRecentMessages(String groupId, String selfQq, int limit) {
        return messageRepository.findRecentByGroupIdAndSelfQq(groupId, selfQq, pageOf(limit));
    }

    /** 只取最近 limit 条（不排除已归档/已删除，口径与 getMessagesByGroupIdAndUserQqList 一致） */
    public List<Message> getRecentMessages(String groupId, List<String> selfQqList, int limit) {
        return messageRepository.findRecentByGroupIdAndSelfQqIn(groupId, selfQqList, pageOf(limit));
    }

    /**
     * 只取最近 limit 条<b>有效</b>消息（排除已归档/已删除），供 AI 分析、群类型识别等抽取场景。
     * 这些场景本来就只用末尾若干条样本，全量加载纯属浪费且会 OOM。
     */
    /** 供 AI 分析/识别取样的最近消息；必须在数据库查询层按接收账号过滤。 */
    public List<Message> getRecentActiveMessages(String groupId, String selfQq, int limit) {
        return messageRepository.findMessagesByGroupIdAndSelfQqWithLimit(groupId, selfQq, pageOf(limit));
    }

    private static Pageable pageOf(int limit) {
        int size = Math.min(Math.max(limit, 1), MAX_GROUP_MESSAGE_FETCH);
        return PageRequest.of(0, size);
    }

    /** keyset 分页：返回 size+1 条用于判断 hasMore。 */
    public List<Message> getMessagesBefore(String groupId, List<String> selfQqs,
                                           long beforeMs, long beforeId, int size) {
        int fetch = Math.min(Math.max(size, 1), MAX_GROUP_MESSAGE_FETCH);
        List<Message> hot = messageRepository.findBeforeCursor(groupId, selfQqs, beforeMs, beforeId,
                PageRequest.of(0, fetch + 1));
        // 热表不足一页时用冷表补位：分页只在冷热边界处多一次查询，平时零开销
        if (hot.size() > fetch || coldArchiveService == null || !coldArchiveService.isAvailable()) {
            return hot;
        }
        int need = fetch + 1 - hot.size();
        List<Message> cold = messageRepository.findBeforeCursorArchive(groupId, selfQqs, beforeMs, beforeId, need);
        if (cold.isEmpty()) {
            return hot;
        }
        List<Message> merged = new ArrayList<>(hot.size() + cold.size());
        merged.addAll(hot);
        merged.addAll(cold);
        // 冷热各自有序，但边界批次可能交错；合并后按同一游标序重排，避免前端出现时间跳跃
        merged.sort(Comparator.comparing(Message::getServerRecvMs,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Message::getId, Comparator.nullsLast(Comparator.reverseOrder())));
        return merged.size() > fetch + 1 ? merged.subList(0, fetch + 1) : merged;
    }

    public List<Message> getMessagesByGroupIdPaged(String groupId, Pageable pageable) {
        return messageRepository.findMessagesByGroupIdWithLimit(groupId, pageable);
    }

    public Long countMessagesByGroupId(String groupId) {
        return messageRepository.countActiveMessagesByGroupId(groupId);
    }

    public List<Message> getMessagesByGroupIdAndUser(String groupId, String selfQq) {
        return messageRepository.findByGroupIdAndSelfQqOrderBySendTimeDesc(groupId, selfQq);
    }

    public List<Message> getMessagesByGroupIdPagedAndUser(String groupId, String selfQq, Pageable pageable) {
        return messageRepository.findMessagesByGroupIdAndSelfQqWithLimit(groupId, selfQq, pageable);
    }

    public Long countMessagesByGroupIdAndUser(String groupId, String selfQq) {
        return messageRepository.countActiveMessagesByGroupIdAndSelfQq(groupId, selfQq);
    }

    public List<String> getUserGroupIds(String selfQq) {
        return messageRepository.findGroupIdsBySelfQq(selfQq);
    }

    public List<Message> getUnprocessedMessages() {
        return messageRepository.findByProcessedFalse();
    }

    public void processAllUnprocessedMessages() {
        List<Message> unprocessedMessages = getUnprocessedMessages();
        for (Message message : unprocessedMessages) {
            messageQueueService.sendAiAnalysis(
                    new AiAnalysisPayload(message.getId(), message.getContent()));
        }
    }

    public void manualArchive(int daysBefore) {
        messageArchiveService.manualArchive(daysBefore);
    }

    /** 物理冷表统计；冷表不可用（非 MySQL）时返回 available=false */
    public Map<String, Object> coldArchiveStats() {
        return coldArchiveService == null ? Map.of("available", false) : coldArchiveService.stats();
    }

    /** 手动触发物理归档，返回实际搬迁行数 */
    public int archiveCold(int days, int batch, int maxBatches) {
        if (coldArchiveService == null) {
            throw new BizException(500, "COLD_ARCHIVE_UNAVAILABLE", "冷表不可用，无法归档");
        }
        return coldArchiveService.archiveOlderThan(days, batch, maxBatches);
    }

    /** 从冷表回搬最新的一批/多批消息回热表，返回实际回搬行数 */
    public int restoreCold(int batch, int maxBatches) {
        if (coldArchiveService == null) {
            throw new BizException(500, "COLD_ARCHIVE_UNAVAILABLE", "冷表不可用，无法回搬");
        }
        return coldArchiveService.restoreNewest(batch, maxBatches);
    }

    public List<Message> getMessagesSinceId(String groupId, List<String> selfQqList, Long afterId) {
        return messageRepository.findNewMessagesAfterId(groupId, selfQqList, afterId);
    }

    public List<Message> getMessagesSinceId(String groupId, String selfQq, Long afterId) {
        List<String> list = java.util.Collections.singletonList(selfQq);
        return messageRepository.findNewMessagesAfterId(groupId, list, afterId);
    }

    /**
     * 获取群聊成员 QQ 号与昵称映射（优先从 NapCat 获取完整群成员，再叠加本地消息发送者）。
     * 用于 @消息 解析：即使某个成员还没发过消息，也能通过群成员列表拿到昵称。
     */
    public List<Map<String, Object>> getGroupMemberNicknames(String groupId) {
        // 使用 LinkedHashMap 保持 NapCat 返回的成员顺序，并去重
        Map<String, String> nicknameMap = new LinkedHashMap<>();

        // 先收集本地消息里出现过的所有 QQ 号（后续用于兜底单独查询）
        List<Object[]> rows = messageRepository.findDistinctSendersByGroupId(groupId);
        Set<String> localQqs = new HashSet<>();
        for (Object[] row : rows) {
            if (row[0] == null) continue;
            String qq = String.valueOf(row[0]);
            localQqs.add(qq);
            String nickname = row[1] != null ? String.valueOf(row[1]) : null;
            if (nickname != null && !nickname.isBlank()) {
                nicknameMap.put(qq, nickname);
            }
        }

        // 2. 从消息内容中的 [CQ:at,qq=xxx] 提取被 @ 的 QQ 号，也可能没发过消息
        try {
            List<String> atContents = messageRepository.findAtContentsByGroupId(groupId);
            Pattern atPattern = Pattern.compile("\\[CQ:at,qq=([^,\\]]+)\\]");
            for (String content : atContents) {
                if (content == null) continue;
                Matcher matcher = atPattern.matcher(content);
                while (matcher.find()) {
                    localQqs.add(matcher.group(1));
                }
            }
        } catch (Exception e) {
            log.error("提取 @目标 QQ 失败: {}", e.getMessage());
        }

        // 3. 优先从 NapCat 拉取完整群成员列表
        try {
            ArrayNode members = imGateway.getGroupMemberList(groupId, true);
            if (members != null) {
                for (int i = 0; i < members.size(); i++) {
                    ObjectNode member = (ObjectNode) members.get(i);
                    if (member == null) continue;
                    JsonNode userIdObj = member.get("user_id");
                    if (userIdObj == null) userIdObj = member.get("userId");
                    if (userIdObj == null) continue;
                    String qq = userIdObj.asText();
                    // 优先使用群名片(card)，其次昵称(nickname)
                    String nickname = member.has("card") ? member.get("card").asText() : "";
                    if (nickname.isBlank()) {
                        nickname = member.has("nickname") ? member.get("nickname").asText() : "";
                    }
                    if (!nickname.isBlank()) {
                        nicknameMap.put(qq, nickname);
                    }
                }
            }
        } catch (Exception e) {
            log.error("从 NapCat 加载群成员失败，回退到本地消息发送者: {}", e.getMessage());
        }

        // 4. 兜底：对本地消息中出现但 NapCat 列表里仍缺失昵称的 QQ，保留本地已有昵称
        // 不再调用 get_group_member_info 单独查询，避免对已退群/不存在的用户产生 Uin2Uid 错误
        log.info("群{}昵称映射数量: {}", groupId, nicknameMap.size());
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, String> entry : nicknameMap.entrySet()) {
            Map<String, Object> map = new HashMap<>();
            map.put("qq", entry.getKey());
            map.put("nickname", entry.getValue());
            result.add(map);
        }
        return result;
    }

    /**
     * 已弃用：基于 QQ 号查询的旧版接口（保留用于兼容旧代码）。
     * 建议使用 getRecentGroups(Long userId, List<String> ownerQqList)。
     */
    @Deprecated
    public List<Map<String, Object>> getRecentGroups(String ownerQq) {
        if (ownerQq == null || ownerQq.isEmpty()) {
            return new ArrayList<>();
        }
        // 走老逻辑：直接把 owner_qq 找到 chat_groups 全部消息。
        List<Group> groups = groupRepository.findByOwnerQqAndActiveTrue(ownerQq);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Group g : groups) {
            Map<String, Object> map = new HashMap<>();
            map.put("groupId", g.getGroupId());
            map.put("groupName", g.getGroupName() != null ? g.getGroupName() : "群聊 " + g.getGroupId());
            map.put("ownerQq", ownerQq);
            map.put("avatar", g.getAvatar() != null ? g.getAvatar()
                    : "https://q.qlogo.cn/headimg_dl?dst_uin=" + g.getGroupId() + "&spec=100");
            map.put("unreadCount", 0L);
            try {
                // chat_groups.groupType 字段是 VARCHAR，存的是枚举名（String）
                map.put("groupType", g.getGroupType());
            } catch (Exception ignored) {
                map.put("groupType", null);
            }
            Long lastRecvMs = messageRepository.findLastMessageTime(g.getGroupId());
            LocalDateTime t = epochMsToLocalDateTime(lastRecvMs);
            map.put("lastMessageTime", t != null ? t.toString()
                    : g.getJoinedTime() != null ? g.getJoinedTime().toString() : null);
            result.add(map);
        }
        result.sort((g1, g2) -> {
            String t1 = (String) g1.get("lastMessageTime");
            String t2 = (String) g2.get("lastMessageTime");
            if (t1 == null) return 1;
            if (t2 == null) return -1;
            return t2.compareTo(t1);
        });
        return result;
    }

    /**
     * 当前用户的所有群聊列表 + 未读消息数。
     *
     * @param userId       系统用户 ID（users.id）
     * @param ownerQqList  该用户绑定的 QQ 号集合（对应 self_qq / owner_qq）
     * @return 群聊列表，每个项包含：groupId/groupName/ownerQq/avatar/unreadCount/lastMessageTime
     */
    public List<Map<String, Object>> getRecentGroupsForUser(Long userId, List<String> ownerQqList) {
        return applyPinsAndSort(userId, collectRecentGroups(userId, ownerQqList, new ArrayList<>()));
    }

    /**
     * 给群列表补置顶标记并排序：置顶优先（最近置顶在前），其余按最后消息时间倒序。
     * groupPinService 缺失（纯单测）时退化为只按时间排序。
     */
    private List<Map<String, Object>> applyPinsAndSort(Long userId, List<Map<String, Object>> rows) {
        if (rows == null) return new ArrayList<>();
        if (rows.isEmpty()) return rows;   // 没有群时不必查置顶
        Map<String, String> pinnedAtMap = new HashMap<>();
        if (userId != null && groupPinService != null) {
            try {
                for (GroupPin pin : groupPinService.listPinned(userId)) {
                    if (pin == null || pin.getGroupId() == null) continue;
                    pinnedAtMap.put(GroupPinService.key(pin.getGroupId(), pin.getOwnerQq()),
                            pin.getPinnedAt() != null ? pin.getPinnedAt().toString() : "");
                }
            } catch (Exception e) {
                log.warn("查询群置顶状态失败 userId={}: {}", userId, e.getMessage());
            }
        }
        for (Map<String, Object> row : rows) {
            if (row == null) continue;
            String owner = row.get("ownerQq") == null ? "" : String.valueOf(row.get("ownerQq"));
            String pinnedAt = pinnedAtMap.get(GroupPinService.key(String.valueOf(row.get("groupId")), owner));
            row.put("pinned", pinnedAt != null);
            row.put("pinnedAt", pinnedAt != null && !pinnedAt.isEmpty() ? pinnedAt : null);
        }
        rows.sort((g1, g2) -> {
            boolean p1 = g1 != null && Boolean.TRUE.equals(g1.get("pinned"));
            boolean p2 = g2 != null && Boolean.TRUE.equals(g2.get("pinned"));
            if (p1 != p2) return p1 ? -1 : 1;
            if (p1) {
                int byPin = compareDesc((String) g1.get("pinnedAt"), (String) g2.get("pinnedAt"));
                if (byPin != 0) return byPin;
            }
            return compareDesc((String) g1.get("lastMessageTime"), (String) g2.get("lastMessageTime"));
        });
        return rows;
    }

    /** 字符串时间倒序比较，null 排最后 */
    private static int compareDesc(String t1, String t2) {
        if (t1 == null && t2 == null) return 0;
        if (t1 == null) return 1;
        if (t2 == null) return -1;
        return t2.compareTo(t1);
    }

    /**
     * 标记群消息已被撤回（OneBot notice.group_recall）。
     * 不物理删除：保留原文用于审计/回溯，前端按 recalled 显示占位。
     */
    @Transactional
    public java.util.Optional<Message> markRecalled(String groupId, String messageId) {
        if (groupId == null || messageId == null) return java.util.Optional.empty();
        java.util.Optional<Message> found = messageRepository.findFirstByGroupIdAndMessageId(groupId, messageId);
        found.ifPresent(m -> {
            if (m.isRecalled()) return;
            m.setRecalled(true);
            m.setRecalledAt(LocalDateTime.now());
            messageRepository.save(m);
            enqueueVectorDelete(m.getId());
            if (kbIndexService != null) {
                kbIndexService.deleteByMessageId(m.getId());
            }
            log.info("消息已标记撤回 groupId={} messageId={}", groupId, messageId);
        });
        return found;
    }

    /** 按 (groupId, ownerQq) 去重，保留同一群在不同绑定 QQ 下的多份视图。 */
    static List<Group> dedupeByGroupAndOwner(List<Group> groups) {
        Map<String, Group> unique = new LinkedHashMap<>();
        if (groups == null) return new ArrayList<>();
        for (Group g : groups) {
            if (g == null || g.getGroupId() == null) continue;
            String key = g.getGroupId() + "|" + (g.getOwnerQq() == null ? "" : g.getOwnerQq());
            unique.putIfAbsent(key, g);
        }
        return new ArrayList<>(unique.values());
    }

    /** 在 QQ 绑定群之外，补上当前用户通过 openid 绑定的官方群。 */
    public List<Map<String, Object>> getRecentGroupsForUser(Long userId, List<String> ownerQqList,
                                                           List<String> officialGroupIds) {
        return applyPinsAndSort(userId, collectRecentGroups(userId, ownerQqList, officialGroupIds));
    }

    /**
     * 组装群列表行（不排序、不补置顶）：
     * 一次群查询拿 owner 群，一次 IN 查询拿官方群，一次统计查询覆盖两者，
     * 最后统一由 {@link #applyPinsAndSort} 补置顶并排序——置顶查询每个请求只跑一次。
     */
    private List<Map<String, Object>> collectRecentGroups(Long userId, List<String> ownerQqList,
                                                          List<String> officialGroupIds) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (userId == null) return rows;

        // 1. 用户绑定 QQ 下的群（同一群被多个绑定 QQ 看到时按 (groupId, ownerQq) 去重）
        List<Group> ownerGroups = new ArrayList<>();
        if (ownerQqList != null && !ownerQqList.isEmpty()) {
            List<Group> found = groupRepository.findByOwnerQqInAndActiveTrue(ownerQqList);
            if (found != null) ownerGroups = dedupeByGroupAndOwner(found);
        }

        // 2. 官方群：一次 IN 查询
        List<Group> officialGroups = new ArrayList<>();
        if (officialGroupIds != null && !officialGroupIds.isEmpty()) {
            List<Group> found = groupRepository.findByGroupIdIn(officialGroupIds);
            if (found != null) officialGroups = found;
        }
        if (ownerGroups.isEmpty() && officialGroups.isEmpty()) return rows;

        // 3. 一次统计查询覆盖 owner + 官方群（快照优先，不可用回退实时聚合）
        java.util.Set<String> allIds = new java.util.LinkedHashSet<>();
        for (Group g : ownerGroups) {
            if (g != null && g.getGroupId() != null) allIds.add(g.getGroupId());
        }
        if (officialGroupIds != null) {
            for (String gid : officialGroupIds) {
                if (gid != null) allIds.add(gid);
            }
        }
        Map<String, Long> lastRecvMsMap = new HashMap<>();
        Map<String, Long> unreadCountMap = new HashMap<>();
        if (!allIds.isEmpty()) {
            fillRecentGroupStats(userId, new ArrayList<>(allIds), lastRecvMsMap, unreadCountMap);
        }

        // 4. 先 owner 行，再补官方行（已在 owner 列表里的群跳过）
        for (Group group : ownerGroups) {
            rows.add(recentGroupRow(group, lastRecvMsMap, unreadCountMap, false));
        }
        if (!officialGroups.isEmpty()) {
            log.info("官方群合并 officialIds={} base={}", officialGroupIds, rows.size());
            java.util.Set<String> existing = new java.util.HashSet<>();
            for (Map<String, Object> row : rows) existing.add(String.valueOf(row.get("groupId")));
            for (Group group : officialGroups) {
                if (group == null || group.getGroupId() == null || existing.contains(group.getGroupId())) continue;
                rows.add(recentGroupRow(group, lastRecvMsMap, unreadCountMap, true));
            }
        }
        return rows;
    }

    /** 群列表统计（lastRecvMs + unreadCount）：快照优先，不可用/异常时回退实时聚合。 */
    private void fillRecentGroupStats(Long userId, List<String> groupIds,
                                      Map<String, Long> lastRecvMsMap, Map<String, Long> unreadCountMap) {
        try {
            List<Object[]> stats = recentGroupStatsService != null
                    ? recentGroupStatsService.statsFor(userId, groupIds)
                    : null;
            if (stats == null) {
                stats = messageRepository.recentGroupStats(userId, groupIds);
            }
            if (stats == null) return;
            for (Object[] row : stats) {
                if (row == null || row.length < 3 || row[0] == null) continue;
                String gid = String.valueOf(row[0]);
                long lastMs = row[1] == null ? 0L : ((Number) row[1]).longValue();
                long unread = row[2] == null ? 0L : ((Number) row[2]).longValue();
                if (lastMs > 0) lastRecvMsMap.put(gid, lastMs);
                unreadCountMap.put(gid, unread);
            }
        } catch (Exception e) {
            log.warn("批量查询群聊统计（最后时间+未读数）失败: {}", e.getMessage());
        }
    }

    /** 单行群信息；官方群的默认头像/群名文案与 owner 群不同。 */
    private Map<String, Object> recentGroupRow(Group group, Map<String, Long> lastRecvMsMap,
                                               Map<String, Long> unreadCountMap, boolean official) {
        String gid = group.getGroupId();
        Map<String, Object> row = new HashMap<>();
        row.put("groupId", gid);
        row.put("groupName", group.getGroupName() != null ? group.getGroupName()
                : (official ? "官方群 " + gid : "群聊 " + gid));
        row.put("ownerQq", group.getOwnerQq() != null ? group.getOwnerQq() : "");
        row.put("avatar", group.getAvatar() != null ? group.getAvatar()
                : (official ? "/images/default-avatar.svg"
                            : "https://q.qlogo.cn/headimg_dl?dst_uin=" + gid + "&spec=100"));
        row.put("unreadCount", unreadCountMap.getOrDefault(gid, 0L));
        try {
            row.put("groupType", group.getGroupType());
        } catch (Exception ignored) {
            row.put("groupType", null);
        }
        Long lastRecvMs = lastRecvMsMap.get(gid);
        LocalDateTime lastTime = (lastRecvMs != null && lastRecvMs > 0)
                ? epochMsToLocalDateTime(lastRecvMs)
                : group.getJoinedTime();
        row.put("lastMessageTime", lastTime != null ? lastTime.toString() : null);
        if (official) row.put("official", true);
        return row;
    }

    public List<Message> getMessagesByGroupIdAndUserQqList(String groupId, List<String> selfQqList) {
        return messageRepository.findByGroupIdAndSelfQqInOrderBySendTimeDesc(groupId, selfQqList);
    }

    public List<Message> getMessagesByGroupIdPagedAndUserQqList(String groupId, List<String> selfQqList, Pageable pageable) {
        return messageRepository.findMessagesByGroupIdAndSelfQqInWithLimit(groupId, selfQqList, pageable);
    }

    public Long countMessagesByGroupIdAndUserQqList(String groupId, List<String> selfQqList) {
        return messageRepository.countActiveMessagesByGroupIdAndSelfQqIn(groupId, selfQqList);
    }

    public Optional<Message> getMessageById(Long id) {
        return messageRepository.findById(id);
    }

    /**
     * 按 ID 批量取消息（一次 IN 查询）。
     * 替代调用方 for 循环里逐个 {@code getMessageById}——那是典型 N+1，选中 100 条消息就是 100 次往返。
     * 注意：返回顺序不保证与入参一致，需要顺序的调用方请自行按入参重排。
     */
    public List<Message> getMessagesByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return messageRepository.findAllById(ids);
    }

    /** 取群类型（按需摘要接口复用，口径与 AI 分析消费者一致；取不到返回 null） */
    public String getGroupTypeByGroupId(String groupId) {
        if (groupId == null || groupId.isBlank()) return null;
        List<Group> groups = groupRepository.safeFindByGroupId(groupId);
        if (groups.isEmpty()) return null;
        String gt = groups.get(0).getGroupType();
        return (gt != null && !gt.isBlank()) ? gt : null;
    }

    /**
     * 单条删除消息（软删除：deleted=true，deletedAt=NOW，记录删除者）
     * 保留 archived 原值（后台归档与用户删除两套独立语义）。
     */
    @Transactional
    public void deleteMessage(Long id, Long userId, List<String> selfQqList) {
        Optional<Message> messageOpt = messageRepository.findById(id);
        if (messageOpt.isPresent()) {
            Message message = messageOpt.get();
            // 属主校验：只有 selfQq 属于当前用户绑定列表才能删除
            if (message.getSelfQq() == null || !selfQqList.contains(message.getSelfQq())) {
                log.warn("user {} attempted to delete message {} with selfQq={} not in bindings", userId, id, message.getSelfQq());
                return;
            }
            message.setDeleted(true);
            message.setDeletedAt(java.time.LocalDateTime.now());
            message.setDeletedBy(userId);
            messageRepository.save(message);
            enqueueVectorDelete(message.getId());
            messageBroadcastService.broadcastMessageUpdate(message);
            if (kbIndexService != null) {
                kbIndexService.deleteByMessageId(message.getId());
            }
            log.info("user {} deleted message {}", userId, id);
        }
    }

    /**
     * 批量删除消息（软删除），并可选同时删除关联的本地文件。
     *
     * @param ids          目标消息 ID 列表
     * @param selfQqList   当前用户绑定的 QQ 号列表（用于权限校验）
     * @param userId       当前用户 ID（写入 deletedBy）
     * @param deleteMedia  true 时同时删除 IMAGE / VIDEO / AUDIO / VOICE 类型消息的本地文件
     * @return 实际删除成功的消息数量
     */
    @Transactional
    public int deleteMessagesByIds(List<Long> ids, List<String> selfQqList, Long userId, boolean deleteMedia) {
        List<Message> messages = messageRepository.findAllById(ids);
        int deletedCount = 0;
        for (Message message : messages) {
            // 权限校验：只能删除自己绑定 QQ 接收的消息
            if (message.getSelfQq() == null || !selfQqList.contains(message.getSelfQq())) {
                continue;
            }
            if (message.isDeleted()) {
                continue; // 已删除的跳过
            }
            message.setDeleted(true);
            message.setDeletedAt(java.time.LocalDateTime.now());
            message.setDeletedBy(userId);
            messageRepository.save(message);
            enqueueVectorDelete(message.getId());
            messageBroadcastService.broadcastMessageUpdate(message);
            if (kbIndexService != null) {
                kbIndexService.deleteByMessageId(message.getId());
            }
            deletedCount++;

            // 删除关联的本地文件（按消息类型判断）
            if (deleteMedia) {
                Message.MessageType type = message.getMessageType();
                if (type != null
                        && (type == Message.MessageType.IMAGE
                            || type == Message.MessageType.VIDEO
                            || type == Message.MessageType.AUDIO
                            || type == Message.MessageType.VOICE)) {
                    try {
                        File media = extractFileFromMessage(message);
                        if (media != null && media.exists()) {
                            if (media.delete()) {
                                log.info("user {} deleted media file {}", userId, media.getAbsolutePath());
                            } else {
                                log.warn("failed to delete media file {}", media.getAbsolutePath());
                            }
                        }
                    } catch (Exception ex) {
                        log.warn("extract file from message {} failed: {}", message.getId(), ex.getMessage());
                    }
                }
            }
        }
        if (deletedCount > 0) {
            log.info("user {} deleted {} messages (media={})", userId, deletedCount, deleteMedia);
        }
        return deletedCount;
    }

    /**
     * 按群聊和消息类型批量删除消息（软删除）。
     *
     * @param groupId      群聊 ID
     * @param types        消息类型列表（如 TEXT, IMAGE, VIDEO, AUDIO, VOICE, FORWARD）
     * @param selfQqList   当前用户绑定的 QQ 号列表（用于权限校验）
     * @param userId       当前用户 ID
     * @param deleteMedia  是否同时删除关联媒体文件
     * @return 实际删除的消息数量
     */
    @Transactional
    public int deleteMessagesByGroupAndTypes(String groupId, List<Message.MessageType> types,
                                              List<String> selfQqList, Long userId, boolean deleteMedia) {
        if (groupId == null || groupId.isEmpty() || types == null || types.isEmpty()
                || selfQqList == null || selfQqList.isEmpty()) {
            return 0;
        }
        List<Message> messages = messageRepository.findByGroupIdAndMessageTypes(groupId, types);
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        List<Long> ids = messages.stream()
                .filter(m -> m.getSelfQq() != null && selfQqList.contains(m.getSelfQq()))
                .map(Message::getId)
                .collect(java.util.stream.Collectors.toList());
        return deleteMessagesByIds(ids, selfQqList, userId, deleteMedia);
    }

    /**
     * 删除群聊会话（硬删除）：彻底删除指定 QQ 下该群的所有消息、媒体文件、群记录和已读状态。
     * 适用于已退出群聊的清理，操作不可恢复。
     *
     * @param groupId   群号
     * @param ownerQq   登录者QQ号（只删除该QQ接收的消息和群记录）
     * @param userId    当前用户ID（用于清理已读状态）
     * @return 删除统计信息：messageCount / mediaCount / groupDeleted / readStateDeleted
     */
    @Transactional
    public Map<String, Object> deleteGroupConversation(String groupId, String ownerQq, Long userId) {
        Map<String, Object> result = new HashMap<>();
        if (groupId == null || groupId.isEmpty()
                || ownerQq == null || ownerQq.isEmpty()
                || userId == null) {
            result.put("success", false);
            result.put("message", "参数无效");
            return result;
        }

        // 1. 查找该QQ在此群的所有消息（包括已软删除的，彻底清理）
        List<Message> messages = messageRepository.findByGroupIdAndSelfQqOrderBySendTimeDesc(groupId, ownerQq);
        int messageCount = messages == null ? 0 : messages.size();
        int mediaCount = 0;

        // 2. 删除关联的本地媒体文件（图片/视频/音频/语音）
        if (messages != null && !messages.isEmpty()) {
            for (Message message : messages) {
                Message.MessageType type = message.getMessageType();
                if (type != null
                        && (type == Message.MessageType.IMAGE
                            || type == Message.MessageType.VIDEO
                            || type == Message.MessageType.AUDIO
                            || type == Message.MessageType.VOICE)) {
                    try {
                        File media = extractFileFromMessage(message);
                        if (media != null && media.exists()) {
                            if (media.delete()) {
                                mediaCount++;
                                log.info("user {} deleted media file on group-delete: {}", userId, media.getAbsolutePath());
                            } else {
                                log.warn("failed to delete media file on group-delete: {}", media.getAbsolutePath());
                            }
                        }
                    } catch (Exception ex) {
                        log.warn("extract file from message {} failed on group-delete: {}", message.getId(), ex.getMessage());
                    }
                }
            }
            // 3. 硬删除所有消息记录
            for (Message message : messages) {
                enqueueVectorDelete(message.getId());
            }
            messageRepository.deleteAll(messages);
            messageRepository.flush();
            if (kbIndexService != null) {
                for (Message m : messages) {
                    kbIndexService.deleteByMessageId(m.getId());
                }
            }
        }

        // 4. 删除群记录（chat_groups 中 groupId + ownerQq 对应的记录）
        int groupDeleted = 0;
        try {
            Optional<Group> groupOpt = groupRepository.findByGroupIdAndOwnerQq(groupId, ownerQq);
            if (groupOpt.isPresent()) {
                groupRepository.delete(groupOpt.get());
                groupRepository.flush();
                groupDeleted = 1;
            }
        } catch (Exception e) {
            log.warn("删除群记录失败 groupId={}, ownerQq={}: {}", groupId, ownerQq, e.getMessage());
        }

        // 5. 删除该用户对此群的已读状态
        int readStateDeleted = 0;
        try {
            Optional<com.qqai.entity.GroupReadState> rsOpt =
                    groupReadStateRepository.findByUserIdAndGroupId(userId, groupId);
            if (rsOpt.isPresent()) {
                groupReadStateRepository.delete(rsOpt.get());
                groupReadStateRepository.flush();
                readStateDeleted = 1;
            }
        } catch (Exception e) {
            log.warn("删除群已读状态失败 groupId={}, userId={}: {}", groupId, userId, e.getMessage());
        }

        log.info("user {} deleted group conversation: groupId={}, ownerQq={}, messages={}, media={}, group={}, readState={}",
                userId, groupId, ownerQq, messageCount, mediaCount, groupDeleted, readStateDeleted);

        result.put("success", true);
        result.put("messageCount", messageCount);
        result.put("mediaCount", mediaCount);
        result.put("groupDeleted", groupDeleted);
        result.put("readStateDeleted", readStateDeleted);
        result.put("message", String.format("已删除 %d 条消息、%d 个媒体文件", messageCount, mediaCount));
        return result;
    }

    private void enqueueVectorDelete(Long messageId) {
        if (kbVectorSyncService != null) {
            kbVectorSyncService.enqueueDelete(messageId);
        }
    }

    /**
     * 从消息 content / fileId 中尝试解析本地文件（以 /images/ 开头的相对路径或绝对路径）。
     * 找不到本地文件时返回 null（避免上层代码 NPE）。
     */
    private File extractFileFromMessage(Message message) {
        String content = message.getContent();
        if (content != null && content.startsWith("/images/")) {
            String relative = content.startsWith("/") ? content.substring(1) : content;
            String relativePath = relative.startsWith("images/") ? relative.substring("images/".length()) : relative;
            java.nio.file.Path basePath = java.nio.file.Paths.get(localStoragePath).toAbsolutePath().normalize();
            java.nio.file.Path path = basePath.resolve(relativePath).normalize();
            // 路径穿越防护：解析后的路径必须以 localStoragePath 为根
            if (!path.startsWith(basePath)) {
                log.warn("路径穿越攻击检测: content={}, resolved={}", content, path);
                return null;
            }
            return path.toFile();
        }
        return null;
    }

    /**
     * 将某群聊标记为已读（upsert group_read_state 的 lastReadTime）
     */
    @Transactional
    public boolean markGroupAsRead(Long userId, String groupId) {
        return markGroupAsRead(userId, groupId, null, null);
    }

    /**
     * 将某群聊标记为已读，并记录「上次看到」锚点（聊天框滚到底时前端上报最后一条消息）。
     * 锚点缺失时取该群当前最后一条消息，避免老客户端把锚点写成 0。
     */
    @Transactional
    public boolean markGroupAsRead(Long userId, String groupId, Long lastSeenMessageId, Long lastSeenRecvMs) {
        if (userId == null || groupId == null || groupId.isEmpty()) return false;
        try {
            long seenId = lastSeenMessageId != null ? lastSeenMessageId : 0L;
            long seenMs = lastSeenRecvMs != null ? lastSeenRecvMs : 0L;
            if (seenId <= 0 || seenMs <= 0) {
                Long maxId = messageRepository.findMaxIdByGroupId(groupId);
                Long maxMs = messageRepository.findLastMessageTime(groupId);
                if (maxId != null) seenId = maxId;
                if (maxMs != null) seenMs = maxMs;
            }
            groupReadStateRepository.upsertReadState(userId, groupId, LocalDateTime.now(), seenId, seenMs);
            return true;
        } catch (Exception e) {
            log.warn("标记群聊 {} 为已读失败: {}", groupId, e.getMessage());
            return false;
        }
    }

    /**
     * 只刷新「已读时间」，保留「上次看到」锚点。
     *
     * <p>进群默认落在最新一条，说明用户已经看到最新消息，侧栏红点应当消除；
     * 但他可能还没回头爬那 N 条旧消息，所以浮条「有 N 条信息未看」和跳转锚点保持不动，
     * 等真正点浮条/滚到底时再由 {@link #markGroupAsRead} 推进锚点。</p>
     */
    @Transactional
    public boolean markGroupSeen(Long userId, String groupId) {
        if (userId == null || groupId == null || groupId.isEmpty()) return false;
        try {
            // 单条 UPDATE 只动 last_read_time：并发下不会把刚推进的锚点读旧再写回去
            LocalDateTime now = LocalDateTime.now();
            if (groupReadStateRepository.touchReadTime(userId, groupId, now) == 0) {
                groupReadStateRepository.upsertReadState(userId, groupId, now, null, null);
            }
            return true;
        } catch (Exception e) {
            log.warn("刷新群聊 {} 的已读时间失败: {}", groupId, e.getMessage());
            return false;
        }
    }

    /**
     * 读取某用户在某群聊的阅读进度（含「上次看到」锚点）；没有记录时返回 null。
     */
    public com.qqai.entity.GroupReadState getGroupReadState(Long userId, String groupId) {
        if (userId == null || groupId == null || groupId.isEmpty()) return null;
        return groupReadStateRepository.findByUserIdAndGroupId(userId, groupId).orElse(null);
    }

    /**
     * 统计某用户在某群「上次看到」之后还有多少条没看。
     * 聊天框浮条用它显示「有 N 条信息未看」，按锚点的接收时间统计，走群+时间的索引。
     */
    public long countUnreadAfterAnchor(Long userId, String groupId, String selfQq) {
        if (userId == null || groupId == null || groupId.isEmpty()) return 0L;
        try {
            com.qqai.entity.GroupReadState state = getGroupReadState(userId, groupId);
            if (state == null) return 0L;
            long sinceMs = state.getLastSeenRecvMs() != null ? state.getLastSeenRecvMs() : 0L;
            if (sinceMs <= 0 && state.getLastReadTime() != null) {
                sinceMs = state.getLastReadTime()
                        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            }
            if (sinceMs <= 0) return 0L;
            String account = selfQq == null || selfQq.isBlank() ? null : selfQq.trim();
            Long count = messageRepository.countUnreadSinceForAccount(groupId, sinceMs, account);
            return count == null ? 0L : count;
        } catch (Exception e) {
            log.warn("统计群聊 {} 未读数失败: {}", groupId, e.getMessage());
            return 0L;
        }
    }

    /**
     * 将某个用户所有群聊标为已读（批量更新 lastReadTime）
     */
    @Transactional
    public boolean markAllAsRead(Long userId) {
        if (userId == null) return false;
        try {
            groupReadStateRepository.markAllAsRead(userId, LocalDateTime.now());
            return true;
        } catch (Exception e) {
            log.warn("将用户 {} 全部群聊标为已读失败: {}", userId, e.getMessage());
            return false;
        }
    }

    // ==================== 按标签 / 关键词搜索（新增能力，不影响既有查询方法） ====================

    /** 搜索结果单次返回上限（与接口契约一致：limit 收敛到 1 ~ 200） */
    public static final int MAX_SEARCH_LIMIT = 200;

    /**
     * LIKE 通配符转义字符（显式写给 SQL 的 {@code ESCAPE}，不依赖 MySQL「默认反斜杠转义」这一方言行为）。
     */
    public static final char LIKE_ESCAPE_CHAR = '!';

    /**
     * 转义 LIKE 模式中的通配符：先转义转义字符本身，再转义 {@code %} 与 {@code _}。
     *
     * <p>例：{@code "50%_a"} → {@code "50!%!_a"}。配合 {@code ESCAPE '!'} 使用时按字面量匹配，
     * 避免用户输入的 {@code %} / {@code _} 把整表扫成「全匹配」。</p>
     */
    public static String escapeLikePattern(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * 按标签 / 关键词搜索某群消息（接口 2：{@code GET /api/messages/search}）。
     *
     * <ul>
     *   <li>只返回 {@code deleted = false} 的消息；</li>
     *   <li>{@code tag} 匹配 {@code ai_tags LIKE %tag%}，{@code keyword} 匹配 {@code content LIKE %keyword%}，
     *       两者都给时用 {@code AND} 取<b>交集</b>；</li>
     *   <li>通配符 {@code %} {@code _} 按字面量处理（见 {@link #escapeLikePattern(String)}）；</li>
     *   <li>按 {@code sendTime} 倒序（同一时间再按 id 倒序，保证分页/截断结果稳定），
     *       {@code limit} 收敛到 1 ~ {@value #MAX_SEARCH_LIMIT}（未传时由接口层的
     *       {@code @RequestParam(defaultValue = "50")} 给出默认值 50）。</li>
     * </ul>
     *
     * @throws BizException 400 tag 与 keyword 都没给
     */
    public List<Message> searchMessages(String groupId, String tag, String keyword, int limit) {
        return searchMessages(groupId, null, tag, keyword, limit);
    }

    /**
     * 群内消息检索，可按接收账号（messages.self_qq）隔离。
     * selfQq 为空时保留旧的整群检索语义；同群可由多个绑定 QQ 分别接收时必须传具体账号。
     */
    public List<Message> searchMessages(String groupId, String selfQq, String tag, String keyword, int limit) {
        String account = selfQq == null || selfQq.isBlank() ? null : selfQq.trim();
        String tagValue = tag == null ? null : tag.trim();
        String keywordValue = keyword == null ? null : keyword.trim();
        boolean hasTag = tagValue != null && !tagValue.isEmpty();
        boolean hasKeyword = keywordValue != null && !keywordValue.isEmpty();
        if (!hasTag && !hasKeyword) {
            throw new BizException(400, "请提供 tag 或 keyword");
        }

        // 收敛写法与 GroupDigestService.findHistory 一致：进入 [1, 200]
        int size = Math.min(Math.max(limit, 1), MAX_SEARCH_LIMIT);

        // 关键词、无标签、走 FULLTEXT(ngram) 时优先倒排索引；不可用/无命中再回退 LIKE
        if (hasKeyword && !hasTag && keywordValue.length() >= 2
                && fullTextSearchSupport != null && fullTextSearchSupport.isAvailable()) {
            try {
                String booleanQuery = toBooleanPhrase(keywordValue);
                List<Message> hits = account == null
                        ? messageRepository.searchFullText(groupId, booleanQuery, size)
                        : messageRepository.searchFullTextBySelfQq(groupId, account, booleanQuery, size);
                if (!hits.isEmpty()) return hits;
            } catch (Exception e) {
                fullTextSearchSupport.markUnavailable();
                log.warn("FULLTEXT 搜索失败，降级 LIKE: {}", e.getMessage());
            }
        }

        // 先扫最近 SEARCH_RECENT_DAYS 天，命中不足再全量回退：
        // 前置通配 LIKE 仍然无法走索引，但把扫描窗口从「全历史」缩到「最近 30 天」。
        long windowStartMs = System.currentTimeMillis() - SEARCH_RECENT_DAYS * 24L * 3600 * 1000;
        List<Message> recent = runSearch(groupId, account, hasTag, tagValue, hasKeyword, keywordValue, size, windowStartMs);
        if (recent.size() >= size) {
            return recent;
        }
        List<Message> full = runSearch(groupId, account, hasTag, tagValue, hasKeyword, keywordValue, size, null);
        return full.isEmpty() ? recent : full;
    }

    @Autowired(required = false)
    private FullTextSearchSupport fullTextSearchSupport;

    /** 搜索优先窗口：先扫最近 N 天，命中不足再全量回退。 */
    private static final long SEARCH_RECENT_DAYS = 30;

    /** 转成 BOOLEAN MODE 短语：去掉引号/反斜杠，整体加引号，避免用户输入被当运算符。 */
    static String toBooleanPhrase(String keyword) {
        String cleaned = keyword.replace("\\", "").replace("\"", "").trim();
        return "\"" + cleaned + "\"";
    }

    private List<Message> runSearch(String groupId, String selfQq, boolean hasTag, String tagValue,
                                    boolean hasKeyword, String keywordValue, int size, Long minServerRecvMs) {
        Specification<Message> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("groupId"), groupId));
            predicates.add(cb.isFalse(root.get("deleted")));
            if (selfQq != null) {
                predicates.add(cb.equal(root.get("selfQq"), selfQq));
            }
            if (minServerRecvMs != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("serverRecvMs"), minServerRecvMs));
            }
            if (hasTag) {
                predicates.add(cb.like(root.get("aiTags"),
                        "%" + escapeLikePattern(tagValue) + "%", LIKE_ESCAPE_CHAR));
            }
            if (hasKeyword) {
                predicates.add(cb.like(root.get("content"),
                        "%" + escapeLikePattern(keywordValue) + "%", LIKE_ESCAPE_CHAR));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Pageable pageable = PageRequest.of(0, size,
                Sort.by(Sort.Direction.DESC, "sendTime").and(Sort.by(Sort.Direction.DESC, "id")));
        return messageRepository.findAll(spec, pageable).getContent();
    }

    /**
     * 毫秒级 epoch 转换为东八区 LocalDateTime（用于展示）。
     */
    private LocalDateTime epochMsToLocalDateTime(Long epochMs) {
        if (epochMs == null) {
            return null;
        }
        return Instant.ofEpochMilli(epochMs).atZone(ZONE_SHANGHAI).toLocalDateTime();
    }

    /**
     * 东八区 LocalDateTime 转换为毫秒级 epoch（用于和 serverRecvMs 比较）。
     */
    private Long localDateTimeToEpochMs(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.atZone(ZONE_SHANGHAI).toInstant().toEpochMilli();
    }
}
