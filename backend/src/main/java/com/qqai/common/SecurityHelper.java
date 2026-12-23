package com.qqai.common;

import com.qqai.entity.UserQqBinding;
import com.qqai.exception.BizException;
import com.qqai.exception.CreditErrorCode;
import com.qqai.repository.GroupRepository;
import com.qqai.repository.UserQqBindingRepository;
import com.qqai.security.AuthPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

@Component
public class SecurityHelper {

    @Autowired
    private UserQqBindingRepository userQqBindingRepository;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private com.qqai.service.OfficialBindingService officialBindingService;

    public Long getCurrentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()) {
            Object principal = authentication.getPrincipal();
            if (principal instanceof AuthPrincipal authPrincipal) {
                return authPrincipal.userId();
            }
        }
        return null;
    }

    public List<String> getCurrentUserQqBindings() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return Collections.emptyList();
        }
        try {
            List<UserQqBinding> bindings = userQqBindingRepository.findByUserIdAndActiveTrue(userId);
            if (bindings == null || bindings.isEmpty()) {
                return Collections.emptyList();
            }
            return bindings.stream()
                    .filter(b -> b != null && b.getQqNumber() != null && !b.getQqNumber().isBlank())
                    .map(UserQqBinding::getQqNumber)
                    .toList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public boolean hasGroupAccess(String groupId, List<String> userQqList) {
        Long currentUserId = getCurrentUserId();
        if (currentUserId != null && officialBindingService.hasAccess(currentUserId, groupId)) {
            return true;
        }
        return hasOwnerQqAccess(groupId, userQqList);
    }

    /**
     * 只查 owner_qq ACL，不再查官方群绑定。
     * 调用方已经自行算过 officialAccess 时用它，避免同一个请求把官方绑定查两遍。
     */
    public List<String> activeGroupOwners(String groupId, List<String> bindings) {
        if (bindings.isEmpty()) return List.of();
        if (bindings.size() == 1) return hasOwnerQqAccess(groupId, bindings) ? bindings : List.of();
        return groupRepository.findActiveOwners(groupId, bindings);
    }

    public boolean hasOwnerQqAccess(String groupId, List<String> userQqList) {
        if (userQqList == null || userQqList.isEmpty()) {
            return false;
        }
        long count = groupRepository.countByGroupIdAndOwnerQqInAndActiveTrue(groupId, userQqList);
        return count > 0;
    }

    public boolean hasGroupAccess(String groupId) {
        List<String> userQqList = getCurrentUserQqBindings();
        return hasGroupAccess(groupId, userQqList);
    }

    /** 仅官方群绑定 ACL（不含普通 QQ 的 owner_qq 访问权）。 */
    public boolean hasOfficialGroupAccess(String groupId) {
        Long currentUserId = getCurrentUserId();
        return currentUserId != null && officialBindingService.hasAccess(currentUserId, groupId);
    }

    /**
     * 以某个消息接收账号访问群：普通 QQ 必须是当前用户的有效绑定且确实是该群 owner；
     * official 只走官方群绑定 ACL。管理员保留跨租户排障能力，但仍须显式给出账号标识。
     */
    public boolean hasAccountAccess(String groupId, String selfQq) {
        if (groupId == null || groupId.isBlank() || selfQq == null || selfQq.isBlank()) {
            return false;
        }
        if (isAdmin()) {
            return true;
        }
        String scope = selfQq.trim();
        if ("official".equals(scope)) {
            return hasOfficialGroupAccess(groupId.trim());
        }
        return getCurrentUserQqBindings().contains(scope)
                && hasOwnerQqAccess(groupId.trim(), List.of(scope));
    }

    public String getCurrentUserRole() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()) {
            Object principal = authentication.getPrincipal();
            if (principal instanceof AuthPrincipal authPrincipal) {
                return authPrincipal.role();
            }
        }
        return null;
    }

    /**
     * 获取当前登录用户名（用于审计日志）。无认证上下文时返回 "system"。
     */
    public String getCurrentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()) {
            Object principal = authentication.getPrincipal();
            if (principal instanceof AuthPrincipal authPrincipal) {
                return authPrincipal.username();
            }
        }
        return "system";
    }

    public Long requireCurrentUserId() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            throw new BizException(401, "UNAUTHORIZED", "未登录或登录已过期");
        }
        return userId;
    }

    public void requireAdmin() {
        String role = getCurrentUserRole();
        if (!"ADMIN".equals(role)) {
            throw new BizException(403, CreditErrorCode.ADMIN_REQUIRED, "需要管理员权限");
        }
    }

    public Long requireAdminUserId() {
        requireAdmin();
        Long userId = getCurrentUserId();
        if (userId == null) {
            throw new BizException(401, "UNAUTHORIZED", "未登录");
        }
        return userId;
    }

    public boolean isAdmin() {
        return "ADMIN".equals(getCurrentUserRole());
    }
}
