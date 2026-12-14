package com.qqai.service;

import com.qqai.exception.BizException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * QQ AI 自动回复运行时配置（私聊 + 群聊）。
 *
 * <p>默认全部关闭；开关与群/人白黑名单可在管理后台「AI 回复」页即时修改并落盘
 * （复用 {@link ConfigService} 的 application-override.properties 机制）。</p>
 *
 * <p>匹配语义：</p>
 * <ul>
 *   <li>总开关 enabled 关闭时，所有自动回复都不触发；</li>
 *   <li>私聊：需要 privateEnabled + 对方 QQ 通过「人」白黑名单；</li>
 *   <li>群聊：需要 groupEnabled + 群号通过「群」白黑名单 + 发送者 QQ 通过「人」白黑名单；</li>
 *   <li>黑名单优先；白名单为空表示不限制；非空时只允许白名单内对象。</li>
 * </ul>
 */
@Service
public class AiReplySettingsService {

    private static final Logger log = LoggerFactory.getLogger(AiReplySettingsService.class);

    public static final String KEY_ENABLED = "ai.reply.enabled";
    public static final String KEY_PRIVATE_ENABLED = "ai.reply.private-enabled";
    public static final String KEY_GROUP_ENABLED = "ai.reply.group-enabled";
    public static final String KEY_GROUP_WHITELIST = "ai.reply.group-whitelist";
    public static final String KEY_GROUP_BLACKLIST = "ai.reply.group-blacklist";
    public static final String KEY_USER_WHITELIST = "ai.reply.user-whitelist";
    public static final String KEY_USER_BLACKLIST = "ai.reply.user-blacklist";

    @Autowired
    private Environment env;

    @Autowired(required = false)
    private ConfigService configService;

    private volatile boolean enabled = false;
    private volatile boolean privateEnabled = false;
    private volatile boolean groupEnabled = false;
    private volatile String groupWhitelist = "";
    private volatile String groupBlacklist = "";
    private volatile String userWhitelist = "";
    private volatile String userBlacklist = "";

    @PostConstruct
    public void init() {
        reload();
    }

    public boolean isEnabled() { return enabled; }
    public boolean isPrivateEnabled() { return privateEnabled; }
    public boolean isGroupEnabled() { return groupEnabled; }
    public String getGroupWhitelist() { return groupWhitelist; }
    public String getGroupBlacklist() { return groupBlacklist; }
    public String getUserWhitelist() { return userWhitelist; }
    public String getUserBlacklist() { return userBlacklist; }

    public List<String> groupWhitelistList() { return splitIds(groupWhitelist); }
    public List<String> groupBlacklistList() { return splitIds(groupBlacklist); }
    public List<String> userWhitelistList() { return splitIds(userWhitelist); }
    public List<String> userBlacklistList() { return splitIds(userBlacklist); }

    /**
     * 判断某条私聊/群聊消息是否允许触发 AI 自动回复。
     *
     * @param groupId     群号（私聊传 null）
     * @param userQq      对方 QQ（私聊为对方，群聊为发送者）
     * @param privateChat true=私聊
     */
    public boolean isAllowed(String groupId, String userQq, boolean privateChat) {
        if (!enabled) return false;
        if (privateChat) {
            if (!privateEnabled) return false;
        } else {
            if (!groupEnabled) return false;
            if (!matchList(groupId, groupWhitelistList(), groupBlacklistList())) return false;
        }
        return matchList(userQq, userWhitelistList(), userBlacklistList());
    }

    private static boolean matchList(String id, List<String> whitelist, List<String> blacklist) {
        String v = id == null ? "" : id.trim();
        if (v.isEmpty()) return false;
        if (blacklist.contains(v)) return false;
        return whitelist.isEmpty() || whitelist.contains(v);
    }

    /** 配置快照（逗号分隔字符串，前端直接编辑）。 */
    public Map<String, Object> toView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", enabled);
        view.put("privateEnabled", privateEnabled);
        view.put("groupEnabled", groupEnabled);
        view.put("groupWhitelist", groupWhitelist);
        view.put("groupBlacklist", groupBlacklist);
        view.put("userWhitelist", userWhitelist);
        view.put("userBlacklist", userBlacklist);
        return view;
    }

    /** 部分字段更新并立即生效，同时落盘。 */
    public synchronized Map<String, Object> update(Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            return toView();
        }
        Map<String, String> persist = new LinkedHashMap<>();
        if (body.containsKey("enabled")) {
            boolean value = parseBool(text(body.get("enabled")), enabled);
            this.enabled = value;
            persist.put(KEY_ENABLED, String.valueOf(value));
        }
        if (body.containsKey("privateEnabled")) {
            boolean value = parseBool(text(body.get("privateEnabled")), privateEnabled);
            this.privateEnabled = value;
            persist.put(KEY_PRIVATE_ENABLED, String.valueOf(value));
        }
        if (body.containsKey("groupEnabled")) {
            boolean value = parseBool(text(body.get("groupEnabled")), groupEnabled);
            this.groupEnabled = value;
            persist.put(KEY_GROUP_ENABLED, String.valueOf(value));
        }
        if (body.containsKey("groupWhitelist")) {
            String value = normalizeIds(body.get("groupWhitelist"), "群白名单");
            this.groupWhitelist = value;
            persist.put(KEY_GROUP_WHITELIST, value);
        }
        if (body.containsKey("groupBlacklist")) {
            String value = normalizeIds(body.get("groupBlacklist"), "群黑名单");
            this.groupBlacklist = value;
            persist.put(KEY_GROUP_BLACKLIST, value);
        }
        if (body.containsKey("userWhitelist")) {
            String value = normalizeIds(body.get("userWhitelist"), "人白名单");
            this.userWhitelist = value;
            persist.put(KEY_USER_WHITELIST, value);
        }
        if (body.containsKey("userBlacklist")) {
            String value = normalizeIds(body.get("userBlacklist"), "人黑名单");
            this.userBlacklist = value;
            persist.put(KEY_USER_BLACKLIST, value);
        }
        if (!persist.isEmpty() && configService != null) {
            try {
                configService.updateConfig(persist);
            } catch (Exception e) {
                log.warn("AI 回复配置落盘失败（内存已生效，重启后可能回退）: {}", e.getMessage());
            }
        }
        Map<String, Object> snapshot = toView();
        log.info("AI 回复配置已更新: {}", snapshot);
        return snapshot;
    }

    public synchronized void reload() {
        Map<String, String> persisted = persistedOverrides();
        this.enabled = parseBool(value(persisted, KEY_ENABLED), false);
        this.privateEnabled = parseBool(value(persisted, KEY_PRIVATE_ENABLED), false);
        this.groupEnabled = parseBool(value(persisted, KEY_GROUP_ENABLED), false);
        this.groupWhitelist = normalizeIds(value(persisted, KEY_GROUP_WHITELIST), "群白名单");
        this.groupBlacklist = normalizeIds(value(persisted, KEY_GROUP_BLACKLIST), "群黑名单");
        this.userWhitelist = normalizeIds(value(persisted, KEY_USER_WHITELIST), "人白名单");
        this.userBlacklist = normalizeIds(value(persisted, KEY_USER_BLACKLIST), "人黑名单");
        log.info("AI 回复配置已加载: enabled={}, privateEnabled={}, groupEnabled={}, groupWhitelist=[{}], "
                        + "groupBlacklist=[{}], userWhitelist=[{}], userBlacklist=[{}]",
                enabled, privateEnabled, groupEnabled, groupWhitelist, groupBlacklist, userWhitelist, userBlacklist);
    }

    /** 把前端传来的字符串/数组规范化为去重逗号串；只接受数字 QQ/群号。 */
    private static String normalizeIds(Object raw, String label) {
        Collection<String> parts = new ArrayList<>();
        if (raw instanceof Collection<?> c) {
            for (Object o : c) if (o != null) parts.add(String.valueOf(o));
        } else if (raw != null) {
            parts.add(String.valueOf(raw));
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : parts) {
            for (String token : part.split("[,，;；\\s]+")) {
                String v = token.trim();
                if (v.isEmpty()) continue;
                if (!v.matches("\\d{1,20}")) {
                    throw new BizException(400, label + "只能包含数字 QQ 号/群号：" + v);
                }
                result.add(v);
            }
        }
        return String.join(",", result);
    }

    public static List<String> splitIds(String raw) {
        if (raw == null || raw.isBlank()) return Collections.emptyList();
        Set<String> ids = new LinkedHashSet<>();
        for (String part : raw.split("[,，;；\\s]+")) {
            String v = part.trim();
            if (!v.isEmpty()) ids.add(v);
        }
        return new ArrayList<>(ids);
    }

    private String value(Map<String, String> persisted, String key) {
        if (persisted.containsKey(key)) {
            String v = persisted.get(key);
            return v == null ? "" : v.trim();
        }
        if (env == null) return "";
        String v = env.getProperty(key);
        return v == null ? "" : v.trim();
    }

    private Map<String, String> persistedOverrides() {
        if (configService == null) return Collections.emptyMap();
        try {
            Map<String, String> overrides = configService.getPersistedOverrides();
            return overrides == null ? Collections.emptyMap() : overrides;
        } catch (Exception e) {
            log.warn("读取 AI 回复配置覆盖失败: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static boolean parseBool(String raw, boolean fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        String v = raw.trim().toLowerCase();
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v) || "on".equals(v)) return true;
        if ("false".equals(v) || "0".equals(v) || "no".equals(v) || "off".equals(v)) return false;
        return fallback;
    }
}
