package com.qqai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImChannelServiceTest {

    private ConfigService configService;
    private Map<String, String> values;

    @BeforeEach
    void setUp() {
        configService = mock(ConfigService.class);
        values = new HashMap<>();
        when(configService.getEffectiveValue(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> values.getOrDefault(inv.getArgument(0), ""));
    }

    private ImChannelService serviceWith(String provider, Map<String, String> extra) {
        values.put("im.provider", provider);
        values.putAll(extra);
        return new ImChannelService(configService);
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
    @DisplayName("官方配置带齐 AppID/AppSecret 时允许切换 im.provider")
    void officialSaveActivatesWhenConfigured() {
        ImChannelService service = serviceWith("napcat", Map.of());
        service.save(Map.of(
                "provider", "official",
                "officialAppId", "102xxxx",
                "officialAppSecret", "secret-123456",
                "officialBotName", "测试机器人",
                "officialAddQrUrl", "/uploads/im/qr.png"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(configService).updateConfig(captor.capture());
        Map<String, String> updates = captor.getValue();
        assertEquals("official", updates.get("im.provider"));
        assertEquals("102xxxx", updates.get("im.official.app-id"));
        assertEquals("secret-123456", updates.get("im.official.app-secret"));
    }

    @Test
    @DisplayName("官方配置缺少 Secret 时只保存配置，不激活")
    void officialSaveWithoutSecretDoesNotActivate() {
        ImChannelService service = serviceWith("napcat", Map.of());
        service.save(Map.of("provider", "official", "officialAppId", "102xxxx"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(configService).updateConfig(captor.capture());
        assertFalse(captor.getValue().containsKey("im.provider"));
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
    @DisplayName("密钥掩码不泄露完整值")
    void maskKeepsOnlyEdges() {
        assertEquals("", ImChannelService.mask(""));
        assertEquals("****", ImChannelService.mask("12345678"));
        assertEquals("abcd****wxyz", ImChannelService.mask("abcdefghwxyz"));
    }
}
