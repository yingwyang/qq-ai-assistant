package com.qqai.controller;

import com.qqai.dto.common.ApiResponse;
import com.qqai.service.MediaDurationBackfill;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 媒体时长补齐（管理端）：{@code POST /api/admin/media-duration/backfill}
 *
 * <p>启动后本就有定时补齐；这个入口用于「刚导入一批历史消息、想立刻看到时长」时手动触发，
 * 返回 {@code {scanned, updated, failed, remaining}}，remaining=true 表示还有下一批可继续点。</p>
 */
@RestController
@RequestMapping("/api/admin/media-duration")
public class MediaDurationAdminController {

    private static final Logger log = LoggerFactory.getLogger(MediaDurationAdminController.class);

    private final MediaDurationBackfill backfill;

    public MediaDurationAdminController(MediaDurationBackfill backfill) {
        this.backfill = backfill;
    }

    @PostMapping("/backfill")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backfill() {
        Map<String, Object> result = backfill.backfill();
        log.info("手动触发媒体时长补齐: {}", result);
        return ResponseEntity.ok(ApiResponse.success(result));
    }
}
