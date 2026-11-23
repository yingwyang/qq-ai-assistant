package com.qqai.controller;

import com.qqai.common.RateLimiterService;
import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.exception.BizException;
import com.qqai.im.official.OfficialTtsService;
import com.qqai.service.AuditLogService;
import com.qqai.service.CreditService;
import com.qqai.service.OfficialBindingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** 官方群 TTS 发送。 */
@RestController
public class OfficialTtsController {

    private static final Logger log = LoggerFactory.getLogger(OfficialTtsController.class);

    private final OfficialTtsService ttsService;
    private final OfficialBindingService bindingService;
    private final SecurityHelper securityHelper;
    private final RateLimiterService rateLimiterService;
    private final CreditService creditService;
    private final AuditLogService auditLogService;

    public OfficialTtsController(OfficialTtsService ttsService, OfficialBindingService bindingService,
                                 SecurityHelper securityHelper, RateLimiterService rateLimiterService,
                                 CreditService creditService, AuditLogService auditLogService) {
        this.ttsService = ttsService;
        this.bindingService = bindingService;
        this.securityHelper = securityHelper;
        this.rateLimiterService = rateLimiterService;
        this.creditService = creditService;
        this.auditLogService = auditLogService;
    }

    @PostMapping("/api/groups/{groupId}/send-tts")
    public ResponseEntity<ApiResponse<Map<String, Object>>> send(@PathVariable String groupId,
                                                                @RequestBody Map<String, Object> body) {
        Long userId = securityHelper.requireCurrentUserId();
        String username = securityHelper.getCurrentUsername();
        if (!securityHelper.isAdmin() && !bindingService.hasAccess(userId, groupId)) {
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", "无权在该官方群发送语音");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(403, "无权在该官方群发送语音"));
        }
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text")).trim();
        if (text.isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, "语音文本不能为空"));
        }
        if (text.length() > 500) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, "语音文本过长，最多 500 字"));
        }
        String character = body.get("character") == null ? null : String.valueOf(body.get("character"));
        Long replyToId = null;
        Object rawReply = body.get("replyToId");
        if (rawReply != null && !String.valueOf(rawReply).isBlank()) {
            try {
                replyToId = Long.valueOf(String.valueOf(rawReply));
            } catch (NumberFormatException e) {
                // 非法 replyToId 按未传处理（与 /send 的容错口径一致），但要留痕便于排查
                log.warn("官方语音 replyToId 非法，按未传处理: {}", rawReply);
            }
        }

        // 与 /api/groups/{groupId}/send 共用同一个限流键，避免 TTS 绕过群发频控
        if (!rateLimiterService.isAllowed("group-send:" + userId, 10, 1)) {
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", "发送被限流（每分钟最多 10 条）");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResponse.error(429, "发送过于频繁，请稍后再试（每分钟最多 10 条）"));
        }

        boolean isAdmin = securityHelper.isAdmin();
        String requestKey = "tts-" + java.util.UUID.randomUUID();
        CreditService.CreditCostResult cost;
        try {
            cost = creditService.spendForTts(userId, text, character, isAdmin, requestKey);
        } catch (BizException e) {
            // 积分不足等业务错误原样返回（文案由 CreditService 统一给出）
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", "扣费被拒绝：" + e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.getCode(), e.getMessage()));
        }

        boolean sent;
        try {
            sent = ttsService.send(groupId, text, character, replyToId);
        } catch (BizException e) {
            refundQuietly(userId, requestKey, cost, "官方语音发送失败");
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.getCode(), e.getMessage()));
        } catch (Exception e) {
            log.warn("官方语音发送异常 groupId={}: {}", groupId, e.getMessage(), e);
            refundQuietly(userId, requestKey, cost, "官方语音发送异常");
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", "发送异常");
            // 不回显内部异常信息，只给可读文案
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ApiResponse.error(502, "语音生成或发送失败，请稍后重试"));
        }

        if (!sent) {
            refundQuietly(userId, requestKey, cost, "官方语音发送失败");
            auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "FAIL", "官方语音发送失败");
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ApiResponse.error(502, "语音生成或发送失败，请稍后重试"));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sent", true);
        data.put("groupId", groupId);
        data.put("cost", cost == null ? 0 : cost.getCost());
        data.put("balance", cost == null ? null : cost.getBalanceAfter());
        auditLogService.log(username, "OFFICIAL_TTS_SEND", "group:" + groupId, "SUCCESS",
                "语音 " + text.length() + " 字，cost=" + (cost == null ? 0 : cost.getCost()));
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    /** 失败退费：幂等（按 requestKey 精确匹配），失败只记日志不覆盖原始错误。 */
    private void refundQuietly(Long userId, String requestKey, CreditService.CreditCostResult cost, String reason) {
        if (userId == null || cost == null || cost.getCost() <= 0) return;
        try {
            creditService.refundForTts(userId, requestKey, reason);
        } catch (Exception e) {
            log.error("官方 TTS 退费失败 userId={} requestKey={}: {}", userId, requestKey, e.getMessage());
        }
    }
}
