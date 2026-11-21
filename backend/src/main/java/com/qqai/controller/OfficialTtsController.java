package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.im.official.OfficialTtsService;
import com.qqai.service.OfficialBindingService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** 官方群 TTS 发送。 */
@RestController
public class OfficialTtsController {

    private final OfficialTtsService ttsService;
    private final OfficialBindingService bindingService;
    private final SecurityHelper securityHelper;

    public OfficialTtsController(OfficialTtsService ttsService, OfficialBindingService bindingService,
                                 SecurityHelper securityHelper) {
        this.ttsService = ttsService;
        this.bindingService = bindingService;
        this.securityHelper = securityHelper;
    }

    @PostMapping("/api/groups/{groupId}/send-tts")
    public ResponseEntity<ApiResponse<Map<String, Object>>> send(@PathVariable String groupId,
                                                                @RequestBody Map<String, Object> body) {
        Long userId = securityHelper.requireCurrentUserId();
        if (!securityHelper.isAdmin() && !bindingService.hasAccess(userId, groupId)) {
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
            try { replyToId = Long.valueOf(String.valueOf(rawReply)); } catch (Exception ignored) {}
        }
        try {
            boolean sent = ttsService.send(groupId, text, character, replyToId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sent", sent);
            data.put("groupId", groupId);
            return sent ? ResponseEntity.ok(ApiResponse.success(data))
                    : ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                        .body(ApiResponse.error(502, "官方语音发送失败"));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error(500, "语音生成/发送失败：" + e.getMessage()));
        }
    }
}
