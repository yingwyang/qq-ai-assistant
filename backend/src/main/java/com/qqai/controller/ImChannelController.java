package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.exception.BizException;
import com.qqai.service.AuditLogService;
import com.qqai.service.ImChannelService;
import com.qqai.capability.im.ImGateway;
import com.qqai.capability.im.ImLoginInfo;
import com.qqai.im.official.OfficialBotGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * IM 渠道配置（ADMIN）与统一接入入口（登录用户）。
 */
@RestController
public class ImChannelController {

    private static final Logger log = LoggerFactory.getLogger(ImChannelController.class);

    private final ImChannelService channelService;
    private final ImGateway imGateway;
    private final OfficialBotGateway officialGateway;
    private final SecurityHelper securityHelper;
    private final AuditLogService auditLogService;

    public ImChannelController(ImChannelService channelService, ImGateway imGateway,
                               OfficialBotGateway officialGateway,
                               SecurityHelper securityHelper, AuditLogService auditLogService) {
        this.channelService = channelService;
        this.imGateway = imGateway;
        this.officialGateway = officialGateway;
        this.securityHelper = securityHelper;
        this.auditLogService = auditLogService;
    }

    @GetMapping("/api/admin/im/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getConfig() {
        return ResponseEntity.ok(ApiResponse.success(channelService.adminConfig()));
    }

    @PutMapping("/api/admin/im/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateConfig(@RequestBody Map<String, String> body) {
        channelService.save(body);
        auditLogService.log(currentUsername(), "IM_CHANNEL_CONFIG", "im", "SUCCESS",
                "保存 IM 渠道配置: provider=" + body.get("provider"));
        return ResponseEntity.ok(ApiResponse.success(channelService.adminConfig()));
    }

    @PostMapping("/api/admin/im/test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> test() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", channelService.configuredProvider().key());
        out.put("restartRequired", channelService.restartRequired());
        out.put("message", channelService.restartRequired()
                ? "配置已保存，重启后端后生效"
                : "当前渠道配置已生效");
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    @GetMapping("/api/system/im/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", channelService.currentProvider().key());
        out.put("providerLabel", channelService.currentProvider().label());
        out.put("configuredProvider", channelService.configuredProvider().key());
        out.put("restartRequired", channelService.restartRequired());
        out.put("capabilities", channelService.capabilities().toMap());
        out.put("officialConfigured", channelService.officialConfigured());
        out.put("officialGatewayReady", channelService.officialGatewayReady());
        out.put("officialGatewayOnline", officialGateway.isOnline());
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    /**
     * 统一“接入入口”：NapCat 是登录二维码；SnowLuma 是 noVNC；官方是添加机器人二维码。
     * 前端不再写死 NapCat 路径。
     */
    @GetMapping("/api/system/im/admission")
    public ResponseEntity<ApiResponse<Map<String, Object>>> admission() {
        ImChannelService.Provider provider = channelService.currentProvider();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", provider.key());
        out.put("providerLabel", provider.label());
        out.put("restartRequired", channelService.restartRequired());

        if (provider == ImChannelService.Provider.SNOWLUMA) {
            if (!securityHelper.isAdmin()) {
                out.put("type", "none");
                out.put("title", "SnowLuma 登录");
                out.put("instructions", "SnowLuma 远程登录入口仅对管理员开放，请联系管理员启动并扫码。");
                out.put("loginState", "restricted");
                return ResponseEntity.ok(ApiResponse.success(out));
            }
            out.put("type", "vnc");
            out.put("title", "SnowLuma 远程登录");
            out.put("actionUrl", channelService.snowLumaVncUrl());
            out.put("instructions", "打开远程桌面后用手机 QQ 扫码登录；登录完成后系统会自动接管 OneBot。");
            out.put("loginState", loginState());
            out.put("configured", channelService.snowLumaConfigured());
            return ResponseEntity.ok(ApiResponse.success(out));
        }

        if (provider == ImChannelService.Provider.OFFICIAL) {
            out.put("type", "qr");
            out.put("title", "添加官方机器人");
            out.put("imageUrl", channelService.officialAddQrUrl());
            out.put("instructions", "用手机 QQ 扫码把官方机器人添加到群/消息列表，并在群设置中开启接收所有消息。");
            out.put("loginState", officialGateway.isOnline() ? "online" : "offline");
            out.put("configured", channelService.officialConfigured());
            out.put("gatewayReady", channelService.officialGatewayReady());
            return ResponseEntity.ok(ApiResponse.success(out));
        }

        out.put("type", "qr");
        out.put("title", "NapCat 登录");
        out.put("imageUrl", "/api/system/napcat/qrcode-image?timestamp=" + System.currentTimeMillis());
        out.put("instructions", "请使用机器人 QQ 扫码登录；登录成功后可关闭本窗口。");
        out.put("loginState", loginState());
        out.put("configured", true);
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    private String loginState() {
        try {
            ImLoginInfo info = imGateway.loginInfo();
            if (info == null) return "offline";
            return "online";
        } catch (Exception e) {
            log.debug("读取 IM 登录态失败: {}", e.getMessage());
            return "offline";
        }
    }

    private String currentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof com.qqai.security.AuthPrincipal ap) {
            return ap.username();
        }
        return "unknown";
    }
}
