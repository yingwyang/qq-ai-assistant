package com.qqai.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 给每个请求打 traceId：写 MDC（日志 pattern 里的 %X{traceId}）并回写响应头 X-Trace-Id。
 *
 * <p>2026-12-13：原来只生成 UUID、不接受客户端值，日志里也还没有 %X 占位。
 * 现在支持前端/网关透传（必须匹配 6–64 位字母数字/下划线/短横线，脏值丢弃重生成），
 * 这样「用户截图里的 X-Trace-Id → application.log 对应行」能直接串起来。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_KEY = "traceId";
    public static final String TRACE_ID_HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = request.getHeader(TRACE_ID_HEADER);
        if (traceId == null || !traceId.matches("[A-Za-z0-9_-]{6,64}")) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        try {
            MDC.put(TRACE_ID_KEY, traceId);
            response.setHeader(TRACE_ID_HEADER, traceId);
            filterChain.doFilter(request, response);
        }
        finally {
            MDC.remove(TRACE_ID_KEY);
        }
    }
}
