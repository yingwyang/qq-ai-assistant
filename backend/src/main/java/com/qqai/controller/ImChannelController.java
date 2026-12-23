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
    private final com.qqai.service.NapCatService napCatService;

    public ImChannelController(ImChannelService channelService, ImGateway imGateway,
                               OfficialBotGateway officialGateway,
                               SecurityHelper securityHelper, AuditLogService auditLogService,
                               com.qqai.service.NapCatService napCatService) {
        this.channelService = channelService;
        this.imGateway = imGateway;
        this.officialGateway = officialGateway;
        this.securityHelper = securityHelper;
        this.auditLogService = auditLogService;
        this.napCatService = napCatService;
    }

    @GetMapping("/api/admin/im/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getConfig() {
        return ResponseEntity.ok(ApiResponse.success(channelService.adminConfig()));
    }

    @PutMapping("/api/admin/im/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateConfig(@RequestBody Map<String, String> body) {
        channelService.save(body);
        // OneBot 地址/Token 属于运行时可应用项：保存后立刻生效，减少“保存了但没反应”
        if (channelService.currentProvider() == ImChannelService.Provider.SNOWLUMA && !channelService.restartRequired()) {
            napCatService.applyOneBotConfig(body.get("onebotApiUrl"), body.get("onebotToken"), body.get("onebotWebuiUrl"));
        }
        auditLogService.log(currentUsername(), "IM_CHANNEL_CONFIG", "im", "SUCCESS",
                "保存 IM 渠道配置: provider=" + body.get("provider"));
        return ResponseEntity.ok(ApiResponse.success(channelService.adminConfig()));
    }

    @PostMapping("/api/admin/im/test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> test() {
        Map<String, Object> out = new LinkedHashMap<>();
        ImChannelService.Provider provider = channelService.configuredProvider();
        out.put("provider", provider.key());
        out.put("restartRequired", channelService.restartRequired());

        // SnowLuma / NapCat 都是 OneBot 11：真正探一次 get_login_info，而不是只回“已保存”
        if (channelService.restartRequired()) {
            out.put("online", false);
            out.put("message", "新渠道尚未启动，重启后端后再测试");
        } else if (provider != ImChannelService.Provider.OFFICIAL) {
            Map<String, Object> probe = napCatService.probeOneBot();
            out.put("onebot", probe);
            boolean reachable = Boolean.TRUE.equals(probe.get("reachable"));
            boolean loggedIn = Boolean.TRUE.equals(probe.get("loggedIn"));
            out.put("online", reachable && loggedIn);
            String channelName = provider == ImChannelService.Provider.SNOWLUMA ? "SnowLuma" : "NapCat";
            if (!reachable) {
                out.put("message", "OneBot HTTP 不可达（" + probe.get("apiUrl") + "），请检查 " + channelName + " 是否启动、端口与 Token");
            } else if (!loggedIn) {
                out.put("message", "OneBot 已连通，但尚未登录 QQ；请打开 noVNC 扫码");
            } else {
                out.put("message", "OneBot 在线：" + probe.get("nickname") + " (" + probe.get("selfId") + ")");
            }
        } else {
            boolean connected = officialGateway.connectedToActiveBot();
            out.put("online", connected);
            out.put("message", connected ? "当前官方机器人网关已连接"
                    : "当前官方机器人网关未连接，请检查启用状态。若已切换机器人，请重启后端");
        }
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
        out.put("officialGatewayOnline", officialGateway.connectedToActiveBot());
        // OneBot 渠道（NapCat / SnowLuma）附上实时连通性，前端不用再猜
        if (channelService.currentProvider() != ImChannelService.Provider.OFFICIAL) {
            out.put("onebot", napCatService.probeOneBot());
        }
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
            boolean vnc = channelService.snowLumaVncConfigured();
            out.put("type", "vnc");
            out.put("title", vnc ? "SnowLuma 远程登录" : "SnowLuma 进程注入");
            // 本地版直接落到「进程注入」页；远程版仍指向 noVNC
            out.put("actionUrl", vnc ? channelService.snowLumaLoginUrl()
                    : channelService.snowLumaWebuiUrl().replaceAll("/+$", "") + "/processes");
            out.put("loginMode", vnc ? "vnc" : "webui");
            out.put("instructions", vnc
                    ? "打开远程桌面后用手机 QQ 扫码登录；登录完成后 OneBot 会自动上线。"
                    : "① 先在本机 QQ 客户端登录（扫码或账号密码）；② 打开 SnowLuma 控制台 →「进程注入」→ 加载；③ 加载成功后 OneBot 的 3000 端口开始监听。");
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
