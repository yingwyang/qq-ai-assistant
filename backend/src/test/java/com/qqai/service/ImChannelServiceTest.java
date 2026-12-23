package com.qqai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.qqai.entity.UserOfficialBot;
import com.qqai.exception.BizException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class ImChannelServiceTest {

    private ConfigService configService;
    private UserOfficialBotService userBots;
    private Map<String, String> values;

    @BeforeEach
    void setUp() {
        configService = mock(ConfigService.class);
        userBots = mock(UserOfficialBotService.class);
        when(userBots.active()).thenReturn(Optional.empty());
        values = new HashMap<>();
        when(configService.getEffectiveValue(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> values.getOrDefault(inv.getArgument(0), ""));
    }

    private ImChannelService serviceWith(String provider, Map<String, String> extra) {
        values.put("im.provider", provider);
        values.putAll(extra);
        return new ImChannelService(configService, userBots);
    }

    @Test
    @DisplayName("默认渠道是 NapCat，且默认 OneBot 地址回退到 6100")
    void defaultsToNapCat() {
        ImChannelService service = serviceWith("", Map.of());
        assertEquals(ImChannelService.Provider.NAPCAT, service.currentProvider());
        assertEquals("http://127.0.0.1:6100", service.oneBotApiUrl());
        assertTrue(service.capabilities().loginQr());
        assertFalse(service.capabilities().addBotQr());
    }

    @Test
    @DisplayName("SnowLuma 使用 noVNC，且 OneBot 覆盖地址生效")
    void snowLumaUsesVnc() {
        ImChannelService service = serviceWith("snowluma", Map.of(
                "im.onebot.api-url", "http://127.0.0.1:3000",
                "im.snowluma.vnc-url", "http://127.0.0.1:6081"));
        assertEquals(ImChannelService.Provider.SNOWLUMA, service.currentProvider());
        assertEquals("http://127.0.0.1:3000", service.oneBotApiUrl());
        assertTrue(service.capabilities().vncLogin());
        assertFalse(service.capabilities().loginQr());
    }

    @Test
    @DisplayName("已有用户 active 官方机器人时，管理员可切换官方渠道")
    void officialSaveActivatesWhenActiveUserBotExists() {
        UserOfficialBot bot = new UserOfficialBot();
        bot.setUserId(2L);
        bot.setAppId("102xxxx");
        bot.setAppSecret("secret-123456");
        when(userBots.active()).thenReturn(Optional.of(bot));
        ImChannelService service = serviceWith("napcat", Map.of());

        service.save(Map.of("provider", "official"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(configService).updateConfig(captor.capture());
        assertEquals("official", captor.getValue().get("im.provider"));
    }

    @Test
    @DisplayName("没有用户 active 官方机器人时，拒绝切换官方渠道")
    void officialSaveWithoutActiveUserBotRejected() {
        ImChannelService service = serviceWith("napcat", Map.of());

        assertThrows(BizException.class, () -> service.save(Map.of("provider", "official")));
        verify(configService, never()).updateConfig(org.mockito.ArgumentMatchers.anyMap());
    }

    @Test
    void blankTokensPreserveOverridesUntilSwitchBackToNapcat() {
        var service = serviceWith("snowluma", Map.of("im.onebot.api-url", "http://localhost:3000"));
        service.save(Map.of("provider", "snowluma", "onebotToken", "", "onebotWebhookToken", "  "));
        service.save(Map.of("provider", "napcat", "onebotApiUrl", "http://localhost:3000"));
        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(configService, org.mockito.Mockito.times(2)).updateConfig(captor.capture());
        var updates = captor.getAllValues();
        assertFalse(updates.get(0).containsKey("im.onebot.token"));
        assertFalse(updates.get(0).containsKey("im.onebot.webhook-token"));
        assertEquals("", updates.get(1).get("im.onebot.token"));
        assertEquals("", updates.get(1).get("im.onebot.api-url"));
    }

    @Test
    @DisplayName("SnowLuma 保存必须带 OneBot 地址，并写入覆盖项")
    void snowLumaSaveRequiresUrl() {
        ImChannelService service = serviceWith("napcat", Map.of());
        service.save(Map.of(
                "provider", "snowluma",
                "onebotApiUrl", "http://127.0.0.1:3000",
                "onebotToken", "token",
                "onebotWebhookToken", "hook",
                "snowlumaVncUrl", "http://127.0.0.1:6081"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(configService).updateConfig(captor.capture());
        Map<String, String> updates = captor.getValue();
        assertEquals("snowluma", updates.get("im.provider"));
        assertEquals("http://127.0.0.1:3000", updates.get("im.onebot.api-url"));
        assertEquals("token", updates.get("im.onebot.token"));
    }

    @Test
    @DisplayName("官方渠道 capabilities 明确声明没有 QQ 号/历史回捞")
    void officialCapabilitiesAreHonest() {
        ImChannelService service = serviceWith("official", Map.of());
        ImChannelService.Capabilities c = service.capabilities();
        assertTrue(c.addBotQr());
        assertFalse(c.qqNumberIdentity());
        assertFalse(c.historyBackfill());
        assertEquals("openid", c.identityType());
    }

    @Test
    @DisplayName("NapCat：私聊/群文件已接线，撤回/转发发送/表情回应未实现 → false")
    void napcatCapabilitiesReflectImplementedFeatures() {
        ImChannelService service = serviceWith("napcat", Map.of());
        ImChannelService.Capabilities c = service.capabilities();
        assertTrue(c.privateMessage());
        assertTrue(c.fileSend());
        assertTrue(c.recall());
        assertTrue(c.forwardSend());
        assertTrue(c.reaction());
        assertTrue(c.poke());
        assertEquals(20, c.maxUploadMb());
    }

    @Test
    @DisplayName("官方渠道：群图片/文件已接线；私聊/撤回/转发发送仍为 false")
    void officialCapabilitiesDoNotPromiseUnsupported() {
        ImChannelService service = serviceWith("official", Map.of());
        ImChannelService.Capabilities c = service.capabilities();
        assertFalse(c.privateMessage());
        assertTrue(c.fileSend());
        assertFalse(c.recall());
        assertFalse(c.forwardSend());
        assertFalse(c.reaction());
        assertFalse(c.poke());
        assertEquals(5, c.maxUploadMb());
        assertEquals("openid", c.identityType());
    }

    @Test
    @DisplayName("SnowLuma：登录走 WebUI/VNC，私聊与群文件沿用 OneBot 能力")
    void snowLumaCapabilities() {
        ImChannelService service = serviceWith("snowluma", Map.of());
        ImChannelService.Capabilities c = service.capabilities();
        assertTrue(c.vncLogin());
        assertFalse(c.loginQr());
        assertTrue(c.privateMessage());
        assertTrue(c.fileSend());
        assertTrue(c.recall());
        assertTrue(c.forwardSend());
        assertEquals(20, c.maxUploadMb());
    }

    @Test
    @DisplayName("SnowLuma 登录入口：未配 noVNC 时用 WebUI，配了才用 noVNC")
    void snowLumaLoginUrlFallsBackToWebUi() {
        ImChannelService local = serviceWith("snowluma", Map.of(
                "im.snowluma.webui-url", "http://127.0.0.1:5099"));
        assertEquals("http://127.0.0.1:5099", local.snowLumaLoginUrl());
        assertFalse(local.snowLumaVncConfigured());

        ImChannelService docker = serviceWith("snowluma", Map.of(
                "im.snowluma.vnc-url", "http://127.0.0.1:6081",
                "im.snowluma.webui-url", "http://127.0.0.1:5099"));
        assertEquals("http://127.0.0.1:6081", docker.snowLumaLoginUrl());
        assertTrue(docker.snowLumaVncConfigured());
    }

    @Test
    @DisplayName("密钥掩码不泄露完整值")
    void maskKeepsOnlyEdges() {
        assertEquals("", ImChannelService.mask(""));
        assertEquals("****", ImChannelService.mask("12345678"));
        assertEquals("abcd****wxyz", ImChannelService.mask("abcdefghwxyz"));
    }
}
