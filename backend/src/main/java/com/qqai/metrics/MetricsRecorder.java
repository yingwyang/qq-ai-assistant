package com.qqai.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 业务指标的小封装：只做「计时 + 计数」，不引入 AOP，调用点显式写一行。
 *
 * <p>指标命名统一 {@code qqai.<域>.<动作>}：
 * <ul>
 *   <li>{@code qqai.inbound}：NapCat 推送进来 → 处理完（含入库）</li>
 *   <li>{@code qqai.ai.chat}：一次 AI 调用（provider=astrbot|fallback，result=ok|error）</li>
 *   <li>{@code qqai.reply.send}：一次消息发送（channel=group|private，result=ok|error）</li>
 * </ul>
 * 配合 {@code /actuator/prometheus} 就能看「收消息→入库→AI→回复」各段耗时与成功率。
 */
@Component
public class MetricsRecorder {

    private final MeterRegistry registry;

    public MetricsRecorder(MeterRegistry registry) {
        this.registry = registry;
    }

    public Timer.Sample start() {
        return Timer.start(registry);
    }

    /**
     * 停止计时并落一条 Timer + 一条 Counter。
     *
     * @param sample   {@link #start()} 返回的样本
     * @param name     指标名（如 qqai.ai.chat）
     * @param result   ok / error，或业务结果标签
     * @param tagPairs 额外标签，按 k1,v1,k2,v2 传入
     */
    public void stop(Timer.Sample sample, String name, String result, String... tagPairs) {
        String[] tags = new String[tagPairs.length + 2];
        tags[0] = "result";
        tags[1] = result == null ? "unknown" : result;
        System.arraycopy(tagPairs, 0, tags, 2, tagPairs.length);
        try {
            sample.stop(Timer.builder(name).tags(tags).publishPercentiles(0.5, 0.95).register(registry));
            Counter.builder(name + ".total").tags(tags).register(registry).increment();
        }
        catch (Exception ignored) {
            // 指标失败不能影响主流程
        }
    }

    /** 只计数（没有耗时可言时用） */
    public void count(String name, String... tagPairs) {
        try {
            Counter.builder(name).tags(tagPairs).register(registry).increment();
        }
        catch (Exception ignored) {
            // ignore
        }
    }

    public double meanMs(Timer timer) {
        return timer == null ? 0 : timer.mean(TimeUnit.MILLISECONDS);
    }
}
