package com.qqai.service;

import com.qqai.entity.GroupPin;
import com.qqai.repository.GroupPinRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 群聊置顶：按 (用户, 群号, 绑定账号) 落库，查询时给 recent-groups 补 pinned 标记。
 */
@Service
public class GroupPinService {

    private static final Logger log = LoggerFactory.getLogger(GroupPinService.class);

    private final GroupPinRepository groupPinRepository;

    public GroupPinService(GroupPinRepository groupPinRepository) {
        this.groupPinRepository = groupPinRepository;
    }

    /** 复合键：群号 + 所属账号，避免同名群在不同 QQ 下互相覆盖 */
    public static String key(String groupId, String ownerQq) {
        return (groupId == null ? "" : groupId) + "|" + (ownerQq == null ? "" : ownerQq);
    }

    public List<GroupPin> listPinned(Long userId) {
        if (userId == null) return new ArrayList<>();
        List<GroupPin> pins = groupPinRepository.findByUserId(userId);
        return pins == null ? new ArrayList<>() : pins;
    }

    /** 置顶（已存在则保留原置顶时间，顺序稳定）；返回落库后的状态 */
    @Transactional
    public Map<String, Object> setPinned(Long userId, String groupId, String ownerQq, boolean pinned) {
        String owner = ownerQq == null ? "" : ownerQq.trim();
        if (!pinned) {
            int removed = groupPinRepository.deleteByUserIdAndGroupIdAndOwnerQq(userId, groupId, owner);
            log.info("取消置顶 userId={} groupId={} ownerQq={} removed={}", userId, groupId, owner, removed);
            return payload(groupId, owner, false, null);
        }
        Optional<GroupPin> existing = groupPinRepository.findByUserIdAndGroupIdAndOwnerQq(userId, groupId, owner);
        GroupPin pin;
        if (existing != null && existing.isPresent()) {
            pin = existing.get();
        } else {
            pin = new GroupPin();
            pin.setUserId(userId);
            pin.setGroupId(groupId);
            pin.setOwnerQq(owner);
            pin.setPinnedAt(LocalDateTime.now());
            pin = groupPinRepository.save(pin);
            log.info("置顶群 userId={} groupId={} ownerQq={}", userId, groupId, owner);
        }
        return payload(groupId, owner, true,
                pin.getPinnedAt() != null ? pin.getPinnedAt().toString() : null);
    }

    private Map<String, Object> payload(String groupId, String ownerQq, boolean pinned, String pinnedAt) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("groupId", groupId);
        data.put("ownerQq", ownerQq);
        data.put("pinned", pinned);
        data.put("pinnedAt", pinnedAt);
        return data;
    }
}
