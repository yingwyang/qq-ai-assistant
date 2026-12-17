package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.service.CreditRiskService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * 后台成本风控只读视图。熔断阈值来自部署配置（环境变量），后台展示生效值而不提供在线改阈值，
 * 避免一次误操作直接关闭全站保护；事件明细直接来自真实预授权账本，不另做一份可能漂移的统计表。
 */
@RestController
@RequestMapping("/api/credits/admin/risk")
public class AdminCreditRiskController {

    private final SecurityHelper securityHelper;
    private final CreditRiskService creditRiskService;

    public AdminCreditRiskController(SecurityHelper securityHelper, CreditRiskService creditRiskService) {
        this.securityHelper = securityHelper;
        this.creditRiskService = creditRiskService;
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<Map<String, Object>>> summary(
            @RequestParam(required = false) Long userId) {
        securityHelper.requireAdmin();
        return ResponseEntity.ok(ApiResponse.success(creditRiskService.summary(userId)));
    }

    @GetMapping("/incidents")
    public ResponseEntity<ApiResponse<Map<String, Object>>> incidents(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        securityHelper.requireAdmin();
        return ResponseEntity.ok(ApiResponse.success(
                creditRiskService.incidents(userId, from, to, page, size)));
    }
}
