package com.qqai.controller;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import com.qqai.service.CreditRiskService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 业务指标摘要（给后台「组件控制」页的一行健康摘要用）。
 *
 * <p>数据来自 {@link MeterRegistry} 里 {@code qqai.*} 指标：进程启动以来的累计值，
 * 重启归零（不是时序库）。要看趋势/告警请抓 {@code /actuator/prometheus}。
 */
@RestController
@RequestMapping("/api/admin/metrics")
public class AdminMetricsController {

    private final MeterRegistry registry;

    /** 单测直接 new 控制器时可为空；Spring 运行时提供数据库+指标摘要。 */
    @Autowired(required = false)
    private CreditRiskService creditRiskService;

    public AdminMetricsController(MeterRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/summary")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<?> summary() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ai", window("qqai.ai.chat", "qqai.ai.chat.total"));
        data.put("inbound", window("qqai.inbound", "qqai.inbound.total"));
        data.put("reply", window("qqai.reply.send", "qqai.reply.send.total"));
        data.put("tts", window("qqai.tts.synthesize", "qqai.tts.synthesize.total"));
        data.put("ttsQueue", window("qqai.tts.queue", "qqai.tts.queue.total"));
        if (creditRiskService != null) {
            data.put("creditRisk", creditRiskService.processMetrics());
        }
        data.put("uptimeSeconds", uptimeSeconds());
        return ResponseEntity.ok(Map.of("status", "ok", "data", data));
    }

    /**
     * 把「同名 Timer 的多个 tag 组合」汇总成一个窗口：
     * total/error 取 Counter，avg/max 取 Timer（跨 tag 合并总耗时 / 最大耗时）。
     */
    private Map<String, Object> window(String timerName, String counterName) {
        long total = 0;
        long ok = 0;
        for (Counter c : registry.find(counterName).counters()) {
            double v = c.count();
            total += (long) v;
            // result 不只 ok/error：TTS 排队超时用的是 timeout、其它链路以后可能有 skip。
            // 统一口径：只有 result=ok 算成功，其余一律计入失败。
            if ("ok".equals(c.getId().getTag("result"))) {
                ok += (long) v;
            }
        }
        long error = total - ok;
        double totalMs = 0;
        double maxMs = 0;
        for (Timer t : registry.find(timerName).timers()) {
            totalMs += t.totalTime(TimeUnit.MILLISECONDS);
            maxMs = Math.max(maxMs, t.max(TimeUnit.MILLISECONDS));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("error", error);
        out.put("successRate", total == 0 ? null : round((total - error) * 100.0 / total));
        out.put("avgMs", total == 0 ? 0 : round(totalMs / total));
        out.put("maxMs", round(maxMs));
        return out;
    }

    private double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private long uptimeSeconds() {
        var uptime = registry.find("process.uptime").gauge();
        return uptime == null ? 0 : (long) uptime.value();
    }
}
