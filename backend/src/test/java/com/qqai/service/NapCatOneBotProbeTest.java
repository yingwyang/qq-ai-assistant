package com.qqai.service;

import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** SnowLuma/NapCat 共用 OneBot 探测：测试配置按钮必须真的探到 HTTP，而不是只回“已保存”。 */
class NapCatOneBotProbeTest {

    private NapCatService service;
    private CloseableHttpClient httpClient;

    @BeforeEach
    void setUp() {
        service = new NapCatService();
        httpClient = mock(CloseableHttpClient.class);
        ReflectionTestUtils.setField(service, "httpClient", httpClient);
        ReflectionTestUtils.setField(service, "napcatApiUrl", "http://127.0.0.1:3000");
        ReflectionTestUtils.setField(service, "onebotApiUrl", "http://127.0.0.1:3000");
        ReflectionTestUtils.setField(service, "napcatToken", "test-token");
    }

    private void stubResponse(String json) throws Exception {
        CloseableHttpResponse response = mock(CloseableHttpResponse.class);
        HttpEntity entity = new StringEntity(json, StandardCharsets.UTF_8);
        when(response.getEntity()).thenReturn(entity);
        when(httpClient.execute(any(HttpPost.class))).thenReturn(response);
    }

    @Test
    void probeReportsLoggedInAccount() throws Exception {
        stubResponse("{\"status\":\"ok\",\"retcode\":0,\"data\":{\"user_id\":123456,\"nickname\":\"SnowLuma\"}}");

        Map<String, Object> probe = service.probeOneBot();

        assertEquals(true, probe.get("reachable"));
        assertEquals(true, probe.get("loggedIn"));
        assertEquals("123456", probe.get("selfId"));
        assertEquals("SnowLuma", probe.get("nickname"));
        assertEquals("http://127.0.0.1:3000", probe.get("apiUrl"));
    }

    @Test
    void probeReportsUnreachableWhenHttpFails() throws Exception {
        when(httpClient.execute(any(HttpPost.class))).thenThrow(new IOException("Connection refused"));

        Map<String, Object> probe = service.probeOneBot();

        assertEquals(false, probe.get("reachable"));
        assertEquals("IOException", probe.get("error"));
    }

    @Test
    void probeReportsNotLoggedInWhenUserIsZero() throws Exception {
        stubResponse("{\"status\":\"ok\",\"retcode\":0,\"data\":{\"user_id\":0}}");

        Map<String, Object> probe = service.probeOneBot();

        assertEquals(true, probe.get("reachable"));
        assertEquals(false, probe.get("loggedIn"));
    }

    @Test
    void applyConfigTakesEffectWithoutRestart() {
        service.applyOneBotConfig("http://10.0.0.5:3000", "new-token", "http://10.0.0.5:5099");

        assertEquals("http://10.0.0.5:3000", ReflectionTestUtils.getField(service, "onebotApiUrl"));
        assertEquals("http://10.0.0.5:3000", ReflectionTestUtils.getField(service, "napcatApiUrl"));
        assertEquals("new-token", ReflectionTestUtils.getField(service, "napcatToken"));
        assertEquals("http://10.0.0.5:5099", ReflectionTestUtils.getField(service, "napcatWebuiUrl"));
    }
}
