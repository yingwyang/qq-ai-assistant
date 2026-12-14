package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.service.AiReplySettingsService;
import com.qqai.service.AuditLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * QQ AI 自动回复配置：{@code /api/ai-reply/config}（登录用户可用，供用户中心「AI 自动回复」页）
 * 与 {@code /api/admin/ai-reply/config}（管理员路径，URL 层仍要求 ADMIN）。
 *
 * <p>字段：{@code {enabled, privateEnabled, groupEnabled, groupWhitelist, groupBlacklist,
 * userWhitelist, userBlacklist}}，名单为逗号分隔的数字 QQ/群号。保存立即生效并落盘。</p>
 */
@RestController
@RequestMapping({"/api/admin/ai-reply", "/api/ai-reply"})
public class AiReplyAdminController {

    private static final Logger log = LoggerFactory.getLogger(AiReplyAdminController.class);

    @Autowired
    private AiReplySettingsService aiReplySettingsService;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private SecurityHelper securityHelper;

    @GetMapping("/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getConfig() {
        return ResponseEntity.ok(ApiResponse.success(aiReplySettingsService.toView()));
    }

    @PutMapping("/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateConfig(@RequestBody Map<String, Object> body) {
        Map<String, Object> before = aiReplySettingsService.toView();
        Map<String, Object> after = aiReplySettingsService.update(body);
        String detail = "旧=" + before + " 新=" + after;
        auditLogService.log(currentUsername(), "AI_REPLY_CONFIG_UPDATE", "ai.reply", "SUCCESS", detail);
        log.info("管理员更新 AI 回复配置 by {}: {}", currentUsername(), detail);
        return ResponseEntity.ok(ApiResponse.success(after));
    }

    private String currentUsername() {
        try {
            return securityHelper.getCurrentUsername();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
