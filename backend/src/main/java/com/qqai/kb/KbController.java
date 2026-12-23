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
 * 群聊 RAG 检索、原文验证与索引管理接口。
 *
 * <p>权限口径与 {@code GET /api/messages/search} 一致：未登录 401；未绑 QQ 403；
 * 无群可见性 403；管理员跳过群可见性校验。</p>
 */
@RestController
@RequestMapping("/api/kb")
public class KbController {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final KbSearchService searchService;
    private final KbIndexService indexService;
    private final KbVectorHealthService vectorHealthService;
    private final KbProperties properties;
    private final SecurityHelper securityHelper;

    public KbController(KbSearchService searchService, KbIndexService indexService,
                        KbVectorHealthService vectorHealthService,
                        KbProperties properties, SecurityHelper securityHelper) {
        this.searchService = searchService;
        this.indexService = indexService;
        this.vectorHealthService = vectorHealthService;
        this.properties = properties;
        this.securityHelper = securityHelper;
    }

    /** 补索引：{@code POST /api/kb/reindex?groupId=&start=&end=&limit=}，仅 ADMIN。 */
    @org.springframework.web.bind.annotation.PostMapping("/reindex")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reindex(
            @RequestParam String groupId,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(required = false, defaultValue = "1000") int limit) {
        if (!securityHelper.isAdmin()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "仅管理员可补索引"));
        }
        if (groupId == null || groupId.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(400, "groupId 必填"));
        }
        java.time.LocalDateTime from = parseTime(start);
        java.time.LocalDateTime to = parseTime(end);
        int queued = indexService.reindex(groupId, from, to, limit);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("groupId", groupId);
        data.put("queued", queued);
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    private static java.time.LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return java.time.LocalDateTime.parse(value.trim());
        } catch (Exception e) {
            throw new com.qqai.exception.BizException(400, "时间格式应为 yyyy-MM-ddTHH:mm:ss");
        }
    }

    /** 检索群历史片段：{@code GET /api/kb/search?q=&groupId=&selfQq=&topK=5}；必须指定接收账号。 */
    @GetMapping("/search")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> search(
            @RequestParam String q,
            @RequestParam String groupId,
            @RequestParam(required = false) String selfQq,
            @RequestParam(required = false, defaultValue = "0") int topK,
            @RequestParam(required = false, defaultValue = "false") boolean neighbors) {

        Long userId = securityHelper.getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error(401, "未登录"));
        }
        String scope = com.qqai.service.AstrBotConversationService.normalizeScope(selfQq);
        if (scope == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(400, "缺少群所属账号 selfQq"));
        }
        if (!securityHelper.hasAccountAccess(groupId, scope)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "无权访问该账号的群聊记录"));
        }

        List<com.qqai.kb.KbSnippet> snippets = neighbors
                ? searchService.searchWithNeighbors(groupId, scope, q, topK)
                : searchService.search(groupId, scope, q, topK);
        List<Map<String, Object>> data = snippets.stream()
                .map(snippet -> KbController.toView(snippet, neighbors))
                .toList();
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @GetMapping("/evidence")
    public ResponseEntity<ApiResponse<Map<String, Object>>> evidence(
            @RequestParam String groupId, @RequestParam String selfQq, @RequestParam Long messageId) {
        if (securityHelper.getCurrentUserId() == null) {
            return ResponseEntity.status(401).body(ApiResponse.error(401, "未登录"));
        }
        String account = com.qqai.service.AstrBotConversationService.normalizeScope(selfQq);
        if (account == null || groupId.isBlank() || messageId <= 0) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, "缺少有效的群、账号或消息编号"));
        }
        if (!securityHelper.hasAccountAccess(groupId, account)) {
            return ResponseEntity.status(403).body(ApiResponse.error(403, "无权访问该账号的群聊记录"));
        }
        var snippet = searchService.evidence(groupId, account, messageId);
        if (snippet.isEmpty()) {
            return ResponseEntity.status(404).body(ApiResponse.error(404, "原消息已不可用"));
        }
        Map<String, Object> view = toView(snippet.get(), false);
        view.remove("score");
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(ApiResponse.success(view));
    }

    /** 能力与索引状态：{@code GET /api/kb/status?groupId=} */
    @GetMapping("/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(
            @RequestParam(required = false) String groupId) {
        Map<String, Object> data = indexService.status(groupId);
        data.put("mode", "hybrid");
        data.put("vector", true);
        data.put("finalK", properties.getRetrieval().getFinalK());
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    /** 向量库健康巡检：{@code GET /api/kb/vector-health}，仅 ADMIN。 */
    @GetMapping("/vector-health")
    public ResponseEntity<ApiResponse<Map<String, Object>>> vectorHealth() {
        if (!securityHelper.isAdmin()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "仅管理员可查看向量巡检"));
        }
        return ResponseEntity.ok(ApiResponse.success(vectorHealthService.health()));
    }

    /** 手动清理失效向量：{@code POST /api/kb/vector-cleanup}，仅 ADMIN。 */
    @org.springframework.web.bind.annotation.PostMapping("/vector-cleanup")
    public ResponseEntity<ApiResponse<Map<String, Object>>> vectorCleanup() {
        if (!securityHelper.isAdmin()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "仅管理员可清理向量"));
        }
        return ResponseEntity.ok(ApiResponse.success(vectorHealthService.cleanupNow()));
    }

    private static Map<String, Object> toView(KbSnippet snippet, boolean includeNeighbors) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("messageId", snippet.messageId());
        view.put("sendTime", snippet.sendTime() == null ? null : TIME_FORMAT.format(snippet.sendTime()));
        view.put("sender", snippet.sender());
        view.put("content", snippet.content());
        view.put("score", Math.round(snippet.score() * 100) / 100.0);
        if (includeNeighbors) {
            List<Map<String, Object>> expanded = new java.util.ArrayList<>();
            for (com.qqai.kb.KbNeighbor neighbor : snippet.neighbors() == null
                    ? java.util.List.<com.qqai.kb.KbNeighbor>of() : snippet.neighbors()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("messageId", neighbor.messageId());
                item.put("sendTime", neighbor.sendTime() == null ? null : TIME_FORMAT.format(neighbor.sendTime()));
                item.put("sender", neighbor.sender());
                item.put("content", neighbor.content());
                item.put("offset", neighbor.offset());
                expanded.add(item);
            }
            view.put("neighbors", expanded);
        }
        return view;
    }
}
