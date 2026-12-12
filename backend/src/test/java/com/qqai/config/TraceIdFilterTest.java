package com.qqai.config;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

/**
 * traceId 要能：透传客户端给的值、拒绝脏值、写响应头、请求结束后清 MDC（线程池复用不串号）。
 */
class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generatesTraceIdWhenHeaderMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/astrbot/models");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String traceId = response.getHeader(TraceIdFilter.TRACE_ID_HEADER);
        assertNotNull(traceId);
        assertTrue(traceId.matches("[a-f0-9]{12}"), "自动生成的 traceId 应该是 12 位 hex，实际=" + traceId);
    }

    @Test
    void keepsClientSuppliedTraceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/messages");
        request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "web-abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals("web-abc-123", response.getHeader(TraceIdFilter.TRACE_ID_HEADER));
    }

    @Test
    void rejectsDirtyTraceIdAndRegenerates() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/messages");
        // 换行会把日志行拆开，必须丢弃
        request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "bad\nvalue");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String traceId = response.getHeader(TraceIdFilter.TRACE_ID_HEADER);
        assertNotEquals("bad\nvalue", traceId);
        assertTrue(traceId.matches("[a-f0-9]{12}"));
    }

    @Test
    void clearsMdcAfterRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/messages");
        MockHttpServletResponse response = new MockHttpServletResponse();

        MockFilterChain chain = new MockFilterChain(new HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, HttpServletResponse res) {
                assertNotNull(MDC.get(TraceIdFilter.TRACE_ID_KEY));
            }
        });
        filter.doFilter(request, response, chain);

        assertNull(MDC.get(TraceIdFilter.TRACE_ID_KEY));
    }
}
