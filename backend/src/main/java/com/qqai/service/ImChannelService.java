package com.qqai.service;

import com.qqai.exception.BizException;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * IM 接入渠道配置与能力描述。
 *
 * <p>当前支持：
 * <ul>
 *   <li>napcat：本机 NapCat OneBot 11</li>
 *   <li>snowluma：外部 SnowLuma OneBot 11（登录走 noVNC）</li>
 *   <li>official：QQ 官方机器人（WebSocket 最小网关，文本群消息）</li>
 * </ul>
 *
 * <p>当前生效渠道在启动时固定，后台修改后需要重启后端；这样避免两个注入端同时抢号。</p>
 */
@Service
public class ImChannelService {

    public enum Provider {
        NAPCAT("napcat", "NapCat"),
        SNOWLUMA("snowluma", "SnowLuma"),
        OFFICIAL("official", "QQ 官方机器人");

        private final String key;
        private final String label;

        Provider(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() { return key; }
        public String label() { return label; }

        public static Provider from(String raw) {
            if (raw == null || raw.isBlank()) return NAPCAT;
            String v = raw.trim().toLowerCase(Locale.ROOT);
            for (Provider p : values()) {
                if (p.key.equals(v)) return p;
            }
            return NAPCAT;
        }
    }

    public static final String DEFAULT_ONEBOT_API = "http://127.0.0.1:6100";
    public static final String DEFAULT_SNOWLUMA_VNC = "http://127.0.0.1:6081";
    public static final String DEFAULT_SNOWLUMA_WEBUI = "http://127.0.0.1:5099";

    private final ConfigService configService;
    private final UserOfficialBotService userOfficialBots;
    /** 启动时生效的渠道；后台改 im.provider 后只有重启才改变。 */
    private final Provider startupProvider;

    public ImChannelService(ConfigService configService, UserOfficialBotService userOfficialBots) {
        this.configService = configService;
        this.userOfficialBots = userOfficialBots;
        this.startupProvider = Provider.from(configService.getEffectiveValue("im.provider"));
    }

    public Provider currentProvider() {
        return startupProvider;
    }

    public Provider configuredProvider() {
        return Provider.from(configService.getEffectiveValue("im.provider"));
    }

    public boolean restartRequired() {
        return currentProvider() != configuredProvider();
    }

    public boolean isNapCat() {
        return currentProvider() == Provider.NAPCAT;
    }

    public boolean isSnowLuma() {
        return currentProvider() == Provider.SNOWLUMA;
    }

    public boolean isOfficial() {
        return currentProvider() == Provider.OFFICIAL;
    }

    public String oneBotApiUrl() {
        return firstNonBlank(
                configService.getEffectiveValue("im.onebot.api-url"),
                configService.getEffectiveValue("napcat.api-url"),
                DEFAULT_ONEBOT_API);
    }

    public String oneBotToken() {
        return firstNonBlank(
                configService.getEffectiveValue("im.onebot.token"),
                configService.getEffectiveValue("napcat.token"),
                "");
    }

    public String oneBotWebhookToken() {
        return firstNonBlank(
                configService.getEffectiveValue("im.onebot.webhook-token"),
                configService.getEffectiveValue("napcat.webhook-token"),
                "");
    }

    public String oneBotWebuiUrl() {
        return firstNonBlank(
                configService.getEffectiveValue("im.onebot.webui-url"),
                configService.getEffectiveValue("napcat.webui-url"),
                "http://127.0.0.1:6099");
    }

    public String snowLumaVncUrl() {
        return firstNonBlank(configService.getEffectiveValue("im.snowluma.vnc-url"), DEFAULT_SNOWLUMA_VNC);
    }

    public String snowLumaWebuiUrl() {
        return firstNonBlank(configService.getEffectiveValue("im.snowluma.webui-url"), DEFAULT_SNOWLUMA_WEBUI);
    }

    /**
     * SnowLuma 登录入口：显式配置了 noVNC 就用 noVNC（Docker/Linux 形态），
     * 否则用 WebUI（Windows 本地发行版直接在 WebUI 里登录）。
     */
    public String snowLumaLoginUrl() {
        String vnc = configService.getEffectiveValue("im.snowluma.vnc-url");
        if (vnc != null && !vnc.isBlank()) return vnc;
        return snowLumaWebuiUrl();
    }

    public boolean snowLumaVncConfigured() {
        String vnc = configService.getEffectiveValue("im.snowluma.vnc-url");
        return vnc != null && !vnc.isBlank();
    }

    public String officialAppId() {
        if (userOfficialBots != null && userOfficialBots.active().isPresent()) return userOfficialBots.appId();
        return configService.getEffectiveValue("im.official.app-id");
    }

    public String officialAppSecret() {
        if (userOfficialBots != null && userOfficialBots.active().isPresent()) return userOfficialBots.appSecret();
        return configService.getEffectiveValue("im.official.app-secret");
    }

    public String officialBotName() {
        if (userOfficialBots != null && userOfficialBots.active().isPresent()) return userOfficialBots.botName();
        return firstNonBlank(configService.getEffectiveValue("im.official.bot-name"), "QQ 官方机器人");
    }

    public String officialAddQrUrl() {
        if (userOfficialBots != null && userOfficialBots.active().isPresent()) return userOfficialBots.addQrUrl();
        return configService.getEffectiveValue("im.official.add-qr-url");
    }

    public boolean officialConfigured() {
        if (userOfficialBots != null && userOfficialBots.active().isPresent()) return true;
        return !officialAppId().isBlank() && !officialAppSecret().isBlank();
    }

    /** 官方消息网关是否已具备启动条件（用户 active 配置或旧全局配置）。 */
    public boolean officialGatewayReady() {
        return officialConfigured();
    }

    public boolean snowLumaConfigured() {
        return !configService.getEffectiveValue("im.onebot.api-url").isBlank();
    }

    public Map<String, Object> adminConfig() {
        Provider configured = configuredProvider();
        Map<String, Object> onebot = new LinkedHashMap<>();
        onebot.put("apiUrl", oneBotApiUrl());
        onebot.put("tokenConfigured", !oneBotToken().isBlank());
        onebot.put("tokenMasked", mask(oneBotToken()));
        onebot.put("webhookTokenConfigured", !oneBotWebhookToken().isBlank());
        onebot.put("webhookTokenMasked", mask(oneBotWebhookToken()));
        onebot.put("webuiUrl", oneBotWebuiUrl());

        Map<String, Object> snowluma = new LinkedHashMap<>();
        snowluma.put("vncUrl", snowLumaVncUrl());
        snowluma.put("webuiUrl", snowLumaWebuiUrl());
        snowluma.put("configured", snowLumaConfigured());

        Map<String, Object> official = new LinkedHashMap<>();
        official.put("appId", officialAppId());
        official.put("appSecretConfigured", !officialAppSecret().isBlank());
        official.put("appSecretMasked", mask(officialAppSecret()));
        official.put("botName", officialBotName());
        official.put("addQrUrl", officialAddQrUrl());
        official.put("configured", officialConfigured());
        official.put("gatewayReady", officialGatewayReady());
        if (userOfficialBots != null) {
            userOfficialBots.active().ifPresent(a -> {
                official.put("ownerUserId", a.getUserId());
                official.put("active", true);
            });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", configured.key());
        out.put("providerLabel", configured.label());
        out.put("currentProvider", currentProvider().key());
        out.put("currentProviderLabel", currentProvider().label());
        out.put("restartRequired", restartRequired());
        out.put("providers", providerOptions());
        out.put("onebot", onebot);
        out.put("snowluma", snowluma);
        out.put("official", official);
        out.put("capabilities", capabilities().toMap());
        return out;
    }

    public List<Map<String, Object>> providerOptions() {
        return List.of(
                option(Provider.NAPCAT, true, "本机 NapCat · QQ 扫码登录"),
                option(Provider.SNOWLUMA, true, "外部 SnowLuma · noVNC/进程注入"),
                option(Provider.OFFICIAL, officialGatewayReady(), "QQ 官方机器人 · 用户自助认证")
        );
    }

    private Map<String, Object> option(Provider p, boolean available, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", p.key());
        m.put("label", p.label());
        m.put("available", available);
        m.put("description", description);
        return m;
    }

    public void save(Map<String, String> body) {
        if (body == null) throw new BizException(400, "配置不能为空");
        String providerRaw = body.get("provider");
        Provider target = Provider.from(providerRaw);
        if (target == Provider.SNOWLUMA) {
            String api = firstNonBlank(body.get("onebotApiUrl"), configService.getEffectiveValue("im.onebot.api-url"));
            if (api.isBlank()) {
                throw new BizException(400, "SnowLuma 需要填写 OneBot HTTP 地址（默认 http://127.0.0.1:3000）");
            }
        }

        if (target == Provider.OFFICIAL && !officialConfigured()) {
            throw new BizException(400, "请先在用户中心配置并启用官方机器人，再切换官方渠道");
        }
        Map<String, String> updates = new LinkedHashMap<>();
        updates.put("im.provider", target.key());
        if (target == Provider.NAPCAT && configuredProvider() != Provider.NAPCAT) {
            // 切回 NapCat 时恢复 napcat.* 的默认值，不能继续沿用 SnowLuma 的覆盖项。
            updates.put("im.onebot.api-url", "");
            updates.put("im.onebot.token", "");
            updates.put("im.onebot.webhook-token", "");
            updates.put("im.onebot.webui-url", "");
        } else if (target == Provider.SNOWLUMA) {
            if (body.containsKey("onebotApiUrl")) updates.put("im.onebot.api-url", nvl(body.get("onebotApiUrl")));
            if (!nvl(body.get("onebotToken")).isBlank()) updates.put("im.onebot.token", body.get("onebotToken"));
            if (!nvl(body.get("onebotWebhookToken")).isBlank()) updates.put("im.onebot.webhook-token", body.get("onebotWebhookToken"));
            if (body.containsKey("onebotWebuiUrl")) updates.put("im.onebot.webui-url", nvl(body.get("onebotWebuiUrl")));
        }
        if (body.containsKey("snowlumaVncUrl")) updates.put("im.snowluma.vnc-url", nvl(body.get("snowlumaVncUrl")));
        if (body.containsKey("snowlumaWebuiUrl")) updates.put("im.snowluma.webui-url", nvl(body.get("snowlumaWebuiUrl")));
        if (body.containsKey("officialAppId")) updates.put("im.official.app-id", nvl(body.get("officialAppId")));
        if (body.containsKey("officialAppSecret") && !nvl(body.get("officialAppSecret")).isBlank()) {
            updates.put("im.official.app-secret", nvl(body.get("officialAppSecret")));
        }
        if (body.containsKey("officialBotName")) updates.put("im.official.bot-name", nvl(body.get("officialBotName")));
        if (body.containsKey("officialAddQrUrl")) updates.put("im.official.add-qr-url", nvl(body.get("officialAddQrUrl")));

        configService.updateConfig(updates);
    }

    /**
     * 渠道能力位。
     *
     * <p><b>语义</b>：true = 「当前代码已接线，且该渠道支持」；协议支持但业务还没实现的，
     * 一律保持 false，避免前端出现“按钮在、点了报错”的假支持。</p>
     */
    public Capabilities capabilities() {
        return switch (currentProvider()) {
            // NapCat：出站私聊/群文件已接线；撤回/合并转发发送/表情回应尚未实现
            case NAPCAT -> new Capabilities(true, false, false, true, false, true, true, true,
                    true, true, true, true, true, true, 20, "qq");
            // SnowLuma：OneBot 同路径，私聊/群文件/撤回/合并转发/表情回应/戳一戳沿用 NapCatService
            case SNOWLUMA -> new Capabilities(false, true, false, true, false, true, true, true,
                    true, true, true, true, true, true, 20, "qq");
            // 官方：OpenID 私聊使用独立收件箱，群聊合并分享生成文字草稿。
            case OFFICIAL -> new Capabilities(false, false, true, false, false, true, true, true,
                    false, false, true, false, false, false, 5, "openid");
        };
    }

    public record Capabilities(
            boolean loginQr,
            boolean vncLogin,
            boolean addBotQr,
            boolean qqNumberIdentity,
            boolean historyBackfill,
            boolean activePush,
            boolean groupInfo,
            boolean groupMemberList,
            /** 能接收撤回事件并同步删除本地消息（尚未实现，全渠道 false） */
            boolean recall,
            /** 通过 QQ 号发送 OneBot 私聊消息 */
            boolean privateMessage,
            /** 能发群图片/文件（OneBot upload_group_file；官方 files + msg_type=7，单文件上限按渠道） */
            boolean fileSend,
            /** 能发原生合并转发 */
            boolean forwardSend,
            /** 能给消息贴/取消表情（OneBot set_msg_emoji_like） */
            boolean reaction,
            /** 能群内戳一戳（OneBot send_group_poke / group_poke） */
            boolean poke,
            /** 网页附件单文件上限（MB）：OneBot 20MB，官方 Base64 直传 5MB */
            int maxUploadMb,
            String identityType) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("loginQr", loginQr);
            m.put("vncLogin", vncLogin);
            m.put("addBotQr", addBotQr);
            m.put("qqNumberIdentity", qqNumberIdentity);
            m.put("historyBackfill", historyBackfill);
            m.put("activePush", activePush);
            m.put("groupInfo", groupInfo);
            m.put("groupMemberList", groupMemberList);
            m.put("recall", recall);
            m.put("privateMessage", privateMessage);
            m.put("officialDirect", "openid".equals(identityType));
            m.put("fileSend", fileSend);
            m.put("forwardSend", forwardSend);
            m.put("reaction", reaction);
            m.put("poke", poke);
            m.put("maxUploadMb", maxUploadMb);
            m.put("identityType", identityType);
            return m;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }

    private static String nvl(String v) {
        return v == null ? "" : v.trim();
    }

    public static String mask(String value) {
        if (value == null || value.isBlank()) return "";
        if (value.length() <= 8) return "****";
        return value.substring(0, 4) + "****" + value.substring(value.length() - 4);
    }
}
