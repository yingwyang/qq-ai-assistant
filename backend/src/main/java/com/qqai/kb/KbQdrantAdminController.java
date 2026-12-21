package com.qqai.kb;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Qdrant 影子查询状态；不返回 API Key 或查询正文。 */
@RestController
@RequestMapping("/api/kb")
public class KbQdrantAdminController {

    private final SecurityHelper securityHelper;
    private final KbProperties properties;
    private final QdrantKbVectorStore vectorStore;
    private final KbVectorShadowMetrics shadowMetrics;
    private final KbQdrantOpsService opsService;

    public KbQdrantAdminController(SecurityHelper securityHelper, KbProperties properties,
                                   QdrantKbVectorStore vectorStore,
                                   KbVectorShadowMetrics shadowMetrics,
                                   KbQdrantOpsService opsService) {
        this.securityHelper = securityHelper;
        this.properties = properties;
        this.vectorStore = vectorStore;
        this.shadowMetrics = shadowMetrics;
        this.opsService = opsService;
    }

    @GetMapping("/vector-shadow")
    public ResponseEntity<ApiResponse<Map<String, Object>>> shadowStatus() {
        if (!securityHelper.isAdmin()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(403, "仅管理员可查看向量影子状态"));
        }
        KbProperties.Qdrant q = properties.getQdrant();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", q.isEnabled());
        data.put("available", vectorStore.available());
        data.put("mode", q.getMode());
        data.put("collection", q.getCollection());
        data.put("modelVersion", q.getModelVersion());
        data.put("metrics", shadowMetrics.snapshot());
        data.put("ops", opsService.status());
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @org.springframework.web.bind.annotation.PostMapping("/vector-ops/reconcile")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reconcile() {
        if (!securityHelper.isAdmin()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(403, "仅管理员可执行向量对账"));
        }
        return ResponseEntity.ok(ApiResponse.success(opsService.runReconcile()));
    }
}
