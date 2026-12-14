package com.qqai.kb;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 群聊 RAG 检索接口（C1：关键词检索，无向量）。
 *
 * <p>权限口径与 {@code GET /api/messages/search} 一致：未登录 401；未绑 QQ 403；
 * 无群可见性 403；管理员跳过群可见性校验。</p>
 */
@RestController
@RequestMapping("/api/kb")
public class KbController {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final KbSearchService searchService;
    private final KbProperties properties;
    private final SecurityHelper securityHelper;

    public KbController(KbSearchService searchService, KbProperties properties, SecurityHelper securityHelper) {
        this.searchService = searchService;
        this.properties = properties;
        this.securityHelper = securityHelper;
    }

    /** 检索群历史片段：{@code GET /api/kb/search?q=&groupId=&topK=5} */
    @GetMapping("/search")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> search(
            @RequestParam String q,
            @RequestParam String groupId,
            @RequestParam(required = false, defaultValue = "0") int topK) {

        Long userId = securityHelper.getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error(401, "未登录"));
        }
        if (!securityHelper.isAdmin()) {
            List<String> bindings = securityHelper.getCurrentUserQqBindings();
            if (bindings.isEmpty()) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "请先绑定QQ账号"));
            }
            if (!securityHelper.hasGroupAccess(groupId, bindings)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "无权访问该群聊"));
            }
        }

        List<Map<String, Object>> data = searchService.search(groupId, q, topK).stream()
                .map(KbController::toView)
                .toList();
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    /** 能力状态：前端据此决定是否显示「引用群历史」开关。 */
    @GetMapping("/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", properties.isEnabled());
        data.put("mode", "keyword");
        data.put("vector", false);
        data.put("finalK", properties.getRetrieval().getFinalK());
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    private static Map<String, Object> toView(KbSnippet snippet) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("messageId", snippet.messageId());
        view.put("sendTime", snippet.sendTime() == null ? null : TIME_FORMAT.format(snippet.sendTime()));
        view.put("sender", snippet.sender());
        view.put("content", snippet.content());
        view.put("score", Math.round(snippet.score() * 100) / 100.0);
        return view;
    }
}
