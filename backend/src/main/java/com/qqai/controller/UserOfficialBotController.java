package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.im.official.OfficialBotGateway;
import com.qqai.service.AuditLogService;
import com.qqai.service.UserOfficialBotService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** 用户自己的官方机器人配置；当前部署仍只有一个 active gateway。 */
@RestController
public class UserOfficialBotController {

    private final UserOfficialBotService service;
    private final SecurityHelper securityHelper;
    private final AuditLogService auditLogService;
    private final OfficialBotGateway gateway;

    public UserOfficialBotController(UserOfficialBotService service, SecurityHelper securityHelper,
                                     AuditLogService auditLogService, OfficialBotGateway gateway) {
        this.gateway = gateway;
        this.service = service;
        this.securityHelper = securityHelper;
        this.auditLogService = auditLogService;
    }

    @GetMapping("/api/user/official-bot")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getMine() {
        Long userId = securityHelper.getCurrentUserId();
        return ResponseEntity.ok(ApiResponse.success(service.currentView(userId)));
    }

    @PutMapping("/api/user/official-bot")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveMine(@RequestBody Map<String, String> body) {
        Long userId = securityHelper.getCurrentUserId();
        Map<String, Object> data = service.save(userId, body);
        gateway.stopIfBotChanged();
        auditLogService.log(currentUsername(), "OFFICIAL_BOT_CONFIG", "official", "SUCCESS", "保存用户官方机器人配置");
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @PostMapping("/api/user/official-bot/activate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> activateMine() {
        Long userId = securityHelper.getCurrentUserId();
        Map<String, Object> data = service.activate(userId, false);
        gateway.stopIfBotChanged();
        auditLogService.log(currentUsername(), "OFFICIAL_BOT_ACTIVATE", "official", "SUCCESS", "用户启用官方机器人");
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @GetMapping("/api/admin/im/official-bots")
    public ResponseEntity<ApiResponse<Map<String, Object>>> listAll() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bots", service.listAll());
        service.active().ifPresent(a -> {
            out.put("activeUserId", a.getUserId());
            out.put("online", gateway.connected(a.getUserId(), a.getAppId()));
        });
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    @PostMapping("/api/admin/im/official-bots/{userId}/activate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> adminActivate(@PathVariable Long userId) {
        Map<String, Object> data = service.activate(userId, true);
        gateway.stopIfBotChanged();
        auditLogService.log(currentUsername(), "OFFICIAL_BOT_ADMIN_ACTIVATE", "official", "SUCCESS",
                "管理员切换官方机器人 userId=" + userId);
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    private String currentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof com.qqai.security.AuthPrincipal ap) {
            return ap.username();
        }
        return "unknown";
    }
}
