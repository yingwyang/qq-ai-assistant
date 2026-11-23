package com.qqai.controller;

import com.qqai.common.RateLimiterService;
import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import com.qqai.im.official.OfficialTtsService;
import com.qqai.service.AuditLogService;
import com.qqai.service.CreditService;
import com.qqai.service.OfficialBindingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 批次 B：官方 TTS 接口的限流、扣费/退费与错误文案。 */
class OfficialTtsControllerTest {

    private OfficialTtsService ttsService;
    private OfficialBindingService bindingService;
    private SecurityHelper securityHelper;
    private RateLimiterService rateLimiterService;
    private CreditService creditService;
    private AuditLogService auditLogService;
    private OfficialTtsController controller;

    @BeforeEach
    void setUp() {
        ttsService = mock(OfficialTtsService.class);
        bindingService = mock(OfficialBindingService.class);
        securityHelper = mock(SecurityHelper.class);
        rateLimiterService = mock(RateLimiterService.class);
        creditService = mock(CreditService.class);
        auditLogService = mock(AuditLogService.class);
        controller = new OfficialTtsController(ttsService, bindingService, securityHelper,
                rateLimiterService, creditService, auditLogService);
        when(securityHelper.requireCurrentUserId()).thenReturn(7L);
        when(securityHelper.getCurrentUsername()).thenReturn("tester");
        when(securityHelper.isAdmin()).thenReturn(false);
        when(bindingService.hasAccess(7L, "G1")).thenReturn(true);
        when(rateLimiterService.isAllowed(anyString(), anyInt(), anyInt())).thenReturn(true);
    }

    private Map<String, Object> body(String text) {
        Map<String, Object> body = new HashMap<>();
        body.put("text", text);
        return body;
    }

    @Test
    void rejectsWhenNoBinding() throws Exception {
        when(bindingService.hasAccess(7L, "G1")).thenReturn(false);
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.send("G1", body("hi"));
        assertEquals(403, resp.getStatusCode().value());
        verify(ttsService, never()).send(anyString(), anyString(), any(), any());
    }

    @Test
    void rejectsWhenRateLimited() {
        when(rateLimiterService.isAllowed(anyString(), anyInt(), anyInt())).thenReturn(false);
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.send("G1", body("hi"));
        assertEquals(429, resp.getStatusCode().value());
        verify(creditService, never()).spendForTts(any(), anyString(), any(), anyBoolean(), anyString());
    }

    @Test
    void refundsWhenSendReturnsFalse() throws Exception {
        CreditService.CreditCostResult cost = mock(CreditService.CreditCostResult.class);
        when(cost.getCost()).thenReturn(3);
        when(creditService.spendForTts(eq(7L), anyString(), any(), eq(false), anyString())).thenReturn(cost);
        when(ttsService.send(eq("G1"), anyString(), any(), any())).thenReturn(false);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.send("G1", body("你好"));
        assertEquals(502, resp.getStatusCode().value());
        // 失败必须退费，且不能把内部异常抛给前端
        verify(creditService).refundForTts(eq(7L), anyString(), anyString());
        assertEquals("语音生成或发送失败，请稍后重试", resp.getBody().getMessage());
    }

    @Test
    void refundsAndHidesInternalMessageOnException() throws Exception {
        CreditService.CreditCostResult cost = mock(CreditService.CreditCostResult.class);
        when(cost.getCost()).thenReturn(2);
        when(creditService.spendForTts(eq(7L), anyString(), any(), eq(false), anyString())).thenReturn(cost);
        when(ttsService.send(eq("G1"), anyString(), any(), any()))
                .thenThrow(new IllegalStateException("java.net.SocketTimeoutException: connect timed out"));

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.send("G1", body("你好"));
        assertEquals(502, resp.getStatusCode().value());
        assertFalse(resp.getBody().getMessage().contains("SocketTimeout"));
        assertFalse(resp.getBody().getMessage().contains("Exception"));
        verify(creditService).refundForTts(eq(7L), anyString(), anyString());
    }

    @Test
    void successReturnsCostAndBalance() throws Exception {
        CreditService.CreditCostResult cost = mock(CreditService.CreditCostResult.class);
        when(cost.getCost()).thenReturn(2);
        when(cost.getBalanceAfter()).thenReturn(98);
        when(creditService.spendForTts(eq(7L), anyString(), any(), eq(false), anyString())).thenReturn(cost);
        when(ttsService.send(eq("G1"), anyString(), any(), any())).thenReturn(true);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = controller.send("G1", body("你好"));
        assertEquals(200, resp.getStatusCode().value());
        assertEquals(2, resp.getBody().getData().get("cost"));
        assertEquals(98, resp.getBody().getData().get("balance"));
        verify(creditService, never()).refundForTts(any(), anyString(), anyString());
    }
}
