package com.qqai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.UserSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 积分制 vs 自带 Key 的归属判定：
 * 模型前缀命中用户自己配置的提供商、且 key 是完整 key 时，不扣平台积分。
 */
class ByokServiceTest {

    private UserSettingsService userSettingsService;
    private ByokService service;

    @BeforeEach
    void setUp() {
        userSettingsService = mock(UserSettingsService.class);
        service = new ByokService(userSettingsService, new ObjectMapper());
    }

    private void givenProviders(String json) {
        UserSettings settings = new UserSettings();
        settings.setProviders(json);
        when(userSettingsService.findByUserId("2")).thenReturn(Optional.of(settings));
    }

    @Test
    void detectsByokWhenSourceMatchesAndKeyIsComplete() {
        givenProviders("[{\"name\":\"opencodego\",\"baseUrl\":\"https://opencode.ai/inference/go/v1\","
                + "\"apiKey\":\"sk-real-key\"}]");
        assertTrue(service.isByok(2L, "opencodego/deepseek-v4.1-flash"));
        // 名字大小写/空格不影响
        assertTrue(service.isByok(2L, "OpenCodeGo/glm-5.3"));
    }

    @Test
    void maskedKeyMeansNotByok() {
        givenProviders("[{\"name\":\"opencodego\",\"apiKey\":\"oc_s****wPBp\"}]");
        assertFalse(service.isByok(2L, "opencodego/deepseek-v4.1-flash"), "只有掩码说明没存过可用 key");
    }

    @Test
    void unknownSourceIsPlatformBilled() {
        givenProviders("[{\"name\":\"opencodego\",\"apiKey\":\"sk-real-key\"}]");
        assertFalse(service.isByok(2L, "siliconflow/zai-org/GLM-4.5V"));
    }

    @Test
    void defaultModelAndAnonymousRequestsArePlatformBilled() {
        givenProviders("[{\"name\":\"opencodego\",\"apiKey\":\"sk-real-key\"}]");
        assertFalse(service.isByok(2L, "default"));
        assertFalse(service.isByok(2L, ""));
        assertFalse(service.isByok(null, "opencodego/deepseek-v4.1-flash"));
        assertFalse(service.isByok(2L, "bare-model-name"));
    }

    @Test
    void canBeDisabledByConfig() throws Exception {
        givenProviders("[{\"name\":\"opencodego\",\"apiKey\":\"sk-real-key\"}]");
        java.lang.reflect.Field f = ByokService.class.getDeclaredField("byokFree");
        f.setAccessible(true);
        f.set(service, false);
        assertFalse(service.isByok(2L, "opencodego/deepseek-v4.1-flash"));
    }

    @Test
    void normalizeMatchesAstrBotSourceIds() {
        assertEquals("opencode-go", ByokService.normalize("OpenCode Go"));
        assertEquals("opencodego", ByokService.normalize(" OpenCodeGo "));
        assertEquals("my-vendor-2", ByokService.normalize("My Vendor 2"));
    }
}
