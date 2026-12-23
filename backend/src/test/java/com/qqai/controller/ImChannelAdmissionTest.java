package com.qqai.controller;

import com.qqai.capability.im.ImGateway;
import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.im.official.OfficialBotGateway;
import com.qqai.service.AuditLogService;
import com.qqai.service.ImChannelService;
import com.qqai.service.NapCatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** SnowLuma 登录入口：本地版指向「进程注入」页，Docker 版指向 noVNC。 */
class ImChannelAdmissionTest {

    private ImChannelService channelService;
    private SecurityHelper securityHelper;
    private ImGateway imGateway;
    private ImChannelController controller;
    private final OfficialBotGateway gateway = mock(OfficialBotGateway.class);
    private final NapCatService napCat = mock(NapCatService.class);

    @Test
    void channelTestRequiresLiveBotAndSkipsOldChannelDuringSwitch() {
        when(channelService.configuredProvider()).thenReturn(ImChannelService.Provider.OFFICIAL);
        assertEquals(false, controller.test().getBody().getData().get("online"));
        when(gateway.connectedToActiveBot()).thenReturn(true);
        assertEquals(true, controller.test().getBody().getData().get("online"));
        when(channelService.configuredProvider()).thenReturn(ImChannelService.Provider.NAPCAT);
        when(channelService.restartRequired()).thenReturn(true);
        assertEquals(false, controller.test().getBody().getData().get("online"));
        verifyNoInteractions(napCat);
        when(channelService.restartRequired()).thenReturn(false);
        when(napCat.probeOneBot()).thenReturn(Map.of("reachable", true, "loggedIn", false));
        assertEquals(false, controller.test().getBody().getData().get("online"));
    }

    @BeforeEach
    void setUp() throws Exception {
        channelService = mock(ImChannelService.class);
        securityHelper = mock(SecurityHelper.class);
        imGateway = mock(ImGateway.class);
        controller = new ImChannelController(channelService, imGateway,
                gateway, securityHelper, mock(AuditLogService.class), napCat);
        when(securityHelper.isAdmin()).thenReturn(true);
        when(channelService.currentProvider()).thenReturn(ImChannelService.Provider.SNOWLUMA);
        when(imGateway.loginInfo()).thenReturn(null);
    }

    @Test
    void localSnowLumaLinksToProcessInjectionPage() throws Exception {
        when(channelService.snowLumaVncConfigured()).thenReturn(false);
        when(channelService.snowLumaWebuiUrl()).thenReturn("http://127.0.0.1:5099/");

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.admission();
        Map<String, Object> data = resp.getBody().getData();

        assertEquals("webui", data.get("loginMode"));
        assertEquals("http://127.0.0.1:5099/processes", data.get("actionUrl"));
        assertTrue(String.valueOf(data.get("instructions")).contains("进程注入"));
        assertTrue(String.valueOf(data.get("title")).contains("进程注入"));
    }

    @Test
    void dockerSnowLumaStillUsesNoVnc() throws Exception {
        when(channelService.snowLumaVncConfigured()).thenReturn(true);
        when(channelService.snowLumaLoginUrl()).thenReturn("http://127.0.0.1:6081");

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.admission();
        Map<String, Object> data = resp.getBody().getData();

        assertEquals("vnc", data.get("loginMode"));
        assertEquals("http://127.0.0.1:6081", data.get("actionUrl"));
    }
}
