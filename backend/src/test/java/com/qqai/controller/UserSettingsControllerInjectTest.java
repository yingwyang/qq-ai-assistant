package com.qqai.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.UserSettings;
import com.qqai.security.AuthPrincipal;
import com.qqai.service.AstrBotAdminConfigService;
import com.qqai.service.UserSettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面板保存时回传的是掩码 key（oc_s****wPBp）。
 * 如果直接拿掩码去建 provider-source，AstrBot 里就存了一个假 key，或者直接 400；
 * 所以后端必须用库里保存的真实 key 兜底——用户「已经填过 key 的提供商」第二次保存也能注入。
 */
class UserSettingsControllerInjectTest {

    private UserSettingsService userSettingsService;
    private AstrBotAdminConfigService adminConfigService;
    private MockMvc mockMvc;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws Exception {
        userSettingsService = mock(UserSettingsService.class);
        adminConfigService = mock(AstrBotAdminConfigService.class);

        UserSettingsController controller = new UserSettingsController();
        setField(controller, "userSettingsService", userSettingsService);
        setField(controller, "adminConfigService", adminConfigService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.qqai.config.GlobalExceptionHandler())
                .build();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new AuthPrincipal(2L, "xx", "ADMIN", 6),
                        null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void usesStoredRealKeyWhenRequestSendsMaskedKey() throws Exception {
        UserSettings settings = new UserSettings();
        settings.setProviders("[{\"name\":\"opencode\",\"baseUrl\":\"https://opencode.ai/inference/openai/v1\","
                + "\"apiKey\":\"sk-real-from-db\"}]");
        when(userSettingsService.findByUserId("2")).thenReturn(Optional.of(settings));
        when(adminConfigService.injectProvider(anyString(), anyString(), anyString(), anyList()))
                .thenReturn(Map.of("id", "opencode", "sourceAction", "created",
                        "modelsAdded", List.of(), "modelsSkipped", List.of()));

        mockMvc.perform(post("/api/user/providers/inject")
                        .contentType(APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "provider", Map.of("id", "opencode",
                                        "baseUrl", "https://opencode.ai/inference/openai/v1",
                                        "apiKey", "oc_s****wPBp"),
                                "models", List.of("qwen3-coder")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.id").value("opencode"));

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(adminConfigService).injectProvider(eq("opencode"),
                eq("https://opencode.ai/inference/openai/v1"), key.capture(), eq(List.of("qwen3-coder")));
        assertEquals("sk-real-from-db", key.getValue(), "必须用库里真实 key，而不是掩码");
    }

    @Test
    void rejectsWhenNoStoredKeyAndRequestKeyMasked() throws Exception {
        when(userSettingsService.findByUserId("2")).thenReturn(Optional.empty());
        when(adminConfigService.injectProvider(anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new com.qqai.exception.BizException(400, "首次注入需要填写完整的 API Key（当前是掩码值）"));

        mockMvc.perform(post("/api/user/providers/inject")
                        .contentType(APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "provider", Map.of("id", "newone",
                                        "baseUrl", "https://api.example.com/v1",
                                        "apiKey", "sk-n****5678")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("完整")));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
