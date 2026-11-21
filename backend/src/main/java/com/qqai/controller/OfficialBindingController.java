package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.service.OfficialBindingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 用户生成官方群 openid 绑定码 / 查看绑定。 */
@RestController
public class OfficialBindingController {

    private final OfficialBindingService service;
    private final SecurityHelper securityHelper;

    public OfficialBindingController(OfficialBindingService service, SecurityHelper securityHelper) {
        this.service = service;
        this.securityHelper = securityHelper;
    }

    @PostMapping("/api/user/official-bindings/code")
    public ResponseEntity<ApiResponse<Map<String, Object>>> code() {
        return ResponseEntity.ok(ApiResponse.success(service.generateCode(securityHelper.requireCurrentUserId())));
    }

    @GetMapping("/api/user/official-bindings")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list() {
        return ResponseEntity.ok(ApiResponse.success(service.list(securityHelper.requireCurrentUserId())));
    }
}
