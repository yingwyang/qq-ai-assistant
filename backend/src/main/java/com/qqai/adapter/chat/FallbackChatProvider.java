package com.qqai.adapter.chat;

import com.qqai.capability.HealthStatus;
import com.qqai.metrics.MetricsRecorder;
import com.qqai.exception.BizException;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatPurpose;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 带兜底的对话入口：AstrBot 不可达时自动转到 OpenAI 兼容通道。
 *
 * <p>为什么用装饰器而不是改 {@link AstrBotChatAdapter}：后者的职责就是「把业务语义翻译成
 * AstrBot 协议」，把 HTTP 兜底写进去会让边界糊掉；这里只关心「哪个通道能用」。</p>
 *
 * <p>兜底判定刻意保守：网络错误、AstrBot 5xx、空回复和提供商错误正文可以兜底；
 * 4xx（模型不存在、key 无效、参数错误）属于请求本身的问题，换通道也不会变对，必须原样抛出。</p>
 */
@Service
@Primary
public class FallbackChatProvider implements ChatProvider {

    private static final Logger log = LoggerFactory.getLogger(FallbackChatProvider.class);

    private static final String DEFAULT_ERROR_MARKERS = "LLM 响应错误,All chat models failed,AuthenticationError,"
            + "Insufficient Balance,Token is invalid,未找到指定的提供商,RateLimitError,usage limit reached";
    private final ChatProvider primary;
    private final OpenAiCompatChatProvider fallback;
    private final MetricsRecorder metrics;
    private final AtomicLong fallbackUses = new AtomicLong();

    /**
     * AstrBot 在「上游模型失败」时仍然回 HTTP 200，把错误当正文塞进 data：
     * 实测 402 余额不足会得到 {@code "LLM 响应错误: All chat models failed: ... Insufficient Balance"}，
     * 401 key 失效则是 {@code AuthenticationError 401 ... Token is invalid}。
     * 这类 200 文本同样是「不可用」，必须能触发兜底，否则兜底只挡得住连不上，挡不住供应商挂掉。
     */
    private final String errorMarkers;

    /** 单测用：没有 Spring 容器时给一个本地 registry，不产生副作用 */
    public FallbackChatProvider(@Qualifier("astrBotChatAdapter") ChatProvider primary,
                                OpenAiCompatChatProvider fallback) {
        this(primary, fallback, new MetricsRecorder(new SimpleMeterRegistry()), DEFAULT_ERROR_MARKERS);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public FallbackChatProvider(@Qualifier("astrBotChatAdapter") ChatProvider primary,
                                OpenAiCompatChatProvider fallback,
                                MetricsRecorder metrics,
                                @Value("${ai.fallback.error-markers:" + DEFAULT_ERROR_MARKERS + "}") String errorMarkers) {
        this.primary = primary;
        this.fallback = fallback;
        this.metrics = metrics;
        this.errorMarkers = errorMarkers;
    }

    @Override
    public ChatReply chat(ChatRequest request) {
        Timer.Sample sample = metrics.start();
        String[] provider = {"astrbot"};
        String result = "ok";
        try {
            ChatReply reply;
            try {
                reply = primary.chat(request);
            }
            catch (BizException e) {
                if (!"ASTRBOT_EMPTY_REPLY".equals(e.getErrorCode()) || !fallback.isAvailable()) throw e;
                provider[0] = "fallback";
                return fallbackOrRethrow(request, e);
            }
            catch (HttpClientErrorException e) {
                // 4xx：模型不在配置里 / key 无效 —— 这是用户或配置问题，兜底只会掩盖
                result = "error";
                throw e;
            }
            catch (RestClientException e) {
                provider[0] = "fallback";
                return fallbackOrRethrow(request, e);
            }
            catch (IllegalStateException e) {
                // RestTemplate 在连接被拒时可能包成 IllegalStateException（如管道已关闭）
                provider[0] = "fallback";
                return fallbackOrRethrow(request, e);
            }
            if (looksLikeUpstreamError(reply.text())) {
                if (!fallback.isAvailable()) throw modelError(reply.text());
                provider[0] = "fallback";
                return fallbackOrRethrow(request, new IllegalStateException("AstrBot 返回模型错误"));
            }
            return reply;
        }
        catch (RuntimeException e) {
            result = "error";
            throw e;
        }
        finally {
            // 指标标签：谁真正回答了（astrbot / fallback）+ 成败
            metrics.stop(sample, "qqai.ai.chat", result, "provider", provider[0]);
        }
    }

    private BizException modelError(String text) {
        String diagnostic = text.toLowerCase(java.util.Locale.ROOT);
        boolean limited = diagnostic.contains("429") || diagnostic.contains("ratelimiterror")
                || diagnostic.contains("usage limit reached") || diagnostic.contains("insufficient balance")
                || diagnostic.contains("insufficient_quota");
        return new BizException(limited ? 429 : 502, limited
                ? "当前模型额度不足或请求受限，请在 AstrBot 设置中切换默认模型"
                : "当前模型调用失败，请检查 AstrBot 的提供商配置或切换默认模型");
    }

    boolean looksLikeUpstreamError(String text) {
        if (text == null || text.isBlank() || errorMarkers == null || errorMarkers.isBlank()) {
            return false;
        }
        String body = text.stripLeading();
        for (String marker : errorMarkers.split(",")) {
            String m = marker.trim();
            if (!m.isEmpty() && body.regionMatches(true, 0, m, 0, m.length())) {
                return true;
            }
        }
        return false;
    }

    private ChatReply fallbackOrRethrow(ChatRequest request, RuntimeException cause) {
        String purpose = request.purpose() == ChatPurpose.ANALYSIS ? "analysis" : "chat";
        if (!fallback.isAvailable()) {
            log.warn("AstrBot 不可用且未配置兜底通道（purpose={}）：{}", purpose, cause.getClass().getSimpleName());
            throw cause;
        }
        long n = fallbackUses.incrementAndGet();
        log.warn("AstrBot 不可用，改用兜底通道（purpose={}，第 {} 次）：{}", purpose, n, cause.getClass().getSimpleName());
        ChatReply reply = fallback.chat(request);
        if (looksLikeUpstreamError(reply.text())) throw modelError(reply.text());
        return reply;
    }

    @Override
    public HealthStatus health() {
        HealthStatus base = primary.health();
        if (base.healthy()) {
            return base;
        }
        if (fallback.isAvailable()) {
            return new HealthStatus(true, base.detail() + "；已启用兜底：" + fallback.describe());
        }
        return base;
    }

    /** 巡检/诊断用：本进程里兜底实际被用过几次。 */
    public long fallbackUses() {
        return fallbackUses.get();
    }

    public boolean fallbackAvailable() {
        return fallback.isAvailable();
    }
}
