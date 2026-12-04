package com.qqai.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.config.JwtHandshakeInterceptor;
import com.qqai.entity.UserQqBinding;
import com.qqai.repository.GroupRepository;
import com.qqai.repository.UserQqBindingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 前端消息推送 WebSocket。
 *
 * 安全模型:
 * 1. 握手由 JwtHandshakeInterceptor 完成认证(签名/黑名单/tokenVersion),
 *    认证通过后 userId 写入 session attributes;
 * 2. subscribe 时服务端强制校验该用户绑定的 QQ 是否拥有目标群,
 *    杜绝"任意登录用户订阅任意群消息流"的越权问题。
 */
@Component
public class FrontendMessageWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(FrontendMessageWebSocketHandler.class);

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> groupSubscriptions = new ConcurrentHashMap<>();
    /** 反向索引：groupId → sessionIds，广播只遍历该群的订阅者（O(订阅数)） */
    private final Map<String, Set<String>> groupSessions = new ConcurrentHashMap<>();
    private final Set<String> globalSubscriptions = ConcurrentHashMap.newKeySet();
    /**
     * 全局订阅会话的「可推送群」缓存：避免每条消息都对每个会话查一次 DB，
     * 同时避免在广播热路径上抛异常。subscribe_all / 登录态变化时重建。
     */
    private final Map<String, Set<String>> globalAuthorizedGroups = new ConcurrentHashMap<>();

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private UserQqBindingRepository userQqBindingRepository;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private com.qqai.service.OfficialBindingService officialBindingService;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.put(session.getId(), session);
        groupSubscriptions.put(session.getId(), new CopyOnWriteArraySet<>());
        log.debug("前端 WebSocket 已连接: {}", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode json = objectMapper.readTree(message.getPayload());
        String action = json.has("action") ? json.get("action").asText() : null;

        if ("subscribe_all".equals(action)) {
            globalSubscriptions.add(session.getId());
            globalAuthorizedGroups.put(session.getId(), resolveAuthorizedGroups(session));
            session.sendMessage(new TextMessage("{\"type\":\"subscribed_all\"}"));
        } else if ("subscribe".equals(action)) {
            String groupId = json.has("groupId") ? json.get("groupId").asText() : null;
            if (groupId != null && !groupId.isEmpty()) {
                if (!canSubscribe(session, groupId)) {
                    log.warn("【安全】拒绝订阅:userId={} 无权访问群 {}", currentUserId(session), groupId);
                    session.sendMessage(new TextMessage(
                            "{\"type\":\"subscribe_denied\",\"groupId\":\"" + groupId + "\"}"));
                    return;
                }
                groupSubscriptions.computeIfAbsent(session.getId(), id -> new CopyOnWriteArraySet<>()).add(groupId);
                groupSessions.computeIfAbsent(groupId, id -> ConcurrentHashMap.newKeySet()).add(session.getId());
                // 新授权的群同步进全局缓存，避免 global 会话漏推
                globalAuthorizedGroups.computeIfAbsent(session.getId(), id -> ConcurrentHashMap.newKeySet())
                        .add(groupId);
                session.sendMessage(new TextMessage("{\"type\":\"subscribed\",\"groupId\":\"" + groupId + "\"}"));
            }
        } else if ("unsubscribe".equals(action)) {
            String groupId = json.has("groupId") ? json.get("groupId").asText() : null;
            Set<String> subs = groupSubscriptions.get(session.getId());
            if (subs != null && groupId != null) {
                subs.remove(groupId);
                Set<String> sessionsOfGroup = groupSessions.get(groupId);
                if (sessionsOfGroup != null) {
                    sessionsOfGroup.remove(session.getId());
                    if (sessionsOfGroup.isEmpty()) groupSessions.remove(groupId);
                }
            }
        }
    }

    /**
     * 订阅权限校验:会话必须已完成 JWT 握手,且当前用户绑定的 QQ 拥有该群。
     */
    private boolean canSubscribe(WebSocketSession session, String groupId) {
        Long userId = currentUserId(session);
        if (userId == null) {
            return false;
        }
        try {
            // 官方群走独立 openid 绑定，不属于 QQ 号 owner_qq ACL
            if (officialBindingService.hasAccess(userId, groupId)) {
                return true;
            }
            List<UserQqBinding> bindings = userQqBindingRepository.findByUserIdAndActiveTrue(userId);
            if (bindings == null || bindings.isEmpty()) {
                return false;
            }
            List<String> qqList = bindings.stream()
                    .filter(b -> b != null && b.getQqNumber() != null && !b.getQqNumber().isBlank())
                    .map(UserQqBinding::getQqNumber)
                    .toList();
            if (qqList.isEmpty()) {
                return false;
            }
            return groupRepository.countByGroupIdAndOwnerQqInAndActiveTrue(groupId, qqList) > 0;
        } catch (Exception e) {
            log.warn("订阅权限校验失败 groupId={}: {}", groupId, e.getMessage());
            return false;
        }
    }

    private Long currentUserId(WebSocketSession session) {
        Object userId = session.getAttributes().get(JwtHandshakeInterceptor.ATTR_USER_ID);
        return userId instanceof Long l ? l : null;
    }

    public void broadcastToGroup(String groupId, String payload) {
        // 群订阅者 ∪ 有权限的全局订阅者；不再遍历全部在线会话
        Set<String> targets = new java.util.HashSet<>(groupSessions.getOrDefault(groupId, Set.of()));
        for (String sessionId : globalSubscriptions) {
            WebSocketSession session = sessions.get(sessionId);
            if (session == null || !session.isOpen()) continue;
            Set<String> cached = globalAuthorizedGroups.get(sessionId);
            if (cached == null) {
                cached = resolveAuthorizedGroups(session);
                globalAuthorizedGroups.put(sessionId, cached);
            }
            if (cached.contains(groupId)) targets.add(sessionId);
        }
        for (String sessionId : targets) {
            WebSocketSession session = sessions.get(sessionId);
            if (session == null || !session.isOpen()) continue;
            try {
                session.sendMessage(new TextMessage(payload));
            } catch (IOException e) {
                log.warn("发送 WebSocket 消息失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 计算会话可接收的群集合：QQ 绑定群 + 官方 openid 绑定群。
     * 只在 subscribe_all / 缓存未命中时调用，避免广播热路径逐条查库。
     */
    private Set<String> resolveAuthorizedGroups(WebSocketSession session) {
        Set<String> result = ConcurrentHashMap.newKeySet();
        Long userId = currentUserId(session);
        if (userId == null) {
            return result;
        }
        try {
            List<UserQqBinding> bindings = userQqBindingRepository.findByUserIdAndActiveTrue(userId);
            List<String> qqList = (bindings == null ? List.<UserQqBinding>of() : bindings).stream()
                    .filter(b -> b != null && b.getQqNumber() != null && !b.getQqNumber().isBlank())
                    .map(UserQqBinding::getQqNumber)
                    .toList();
            if (!qqList.isEmpty()) {
                // 批量取活跃群，避免 findAll 全表扫描
                List<com.qqai.entity.Group> groups = groupRepository.findByOwnerQqInAndActiveTrue(qqList);
                if (groups != null) {
                    groups.stream()
                            .filter(g -> g != null && g.getGroupId() != null)
                            .forEach(g -> result.add(g.getGroupId()));
                }
            }
            result.addAll(officialBindingService.groupIds(userId));
        } catch (Exception e) {
            log.warn("解析订阅授权群失败 userId={}: {}", userId, e.getMessage());
        }
        return result;
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
        Set<String> ownedGroups = groupSubscriptions.remove(session.getId());
        if (ownedGroups != null) {
            for (String gid : ownedGroups) {
                Set<String> sessionsOfGroup = groupSessions.get(gid);
                if (sessionsOfGroup != null) {
                    sessionsOfGroup.remove(session.getId());
                    if (sessionsOfGroup.isEmpty()) groupSessions.remove(gid);
                }
            }
        }
        globalSubscriptions.remove(session.getId());
        globalAuthorizedGroups.remove(session.getId());
        log.debug("前端 WebSocket 已断开: {}", session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WebSocket 传输错误: {}", exception.getMessage());
        afterConnectionClosed(session, CloseStatus.SERVER_ERROR);
    }
}
