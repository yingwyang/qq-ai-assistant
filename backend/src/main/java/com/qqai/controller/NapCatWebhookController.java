package com.qqai.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * NapCat Webhook 控制器 - 转发到 RootWebhookController 处理
 */
@RestController
@RequestMapping("/api/napcat")
public class NapCatWebhookController {

    @Autowired
    private RootWebhookController rootWebhookController;

    @Autowired(required = false)
    private com.qqai.metrics.MetricsRecorder metrics;

    /**
     * 接收 NapCat 的消息推送 - 根路径，转发到 RootWebhookController 处理
     */
    @PostMapping("")
    public ResponseEntity<?> receiveMessageRoot(
            @RequestBody String payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestHeader(value = "X-Self-ID", required = false) String selfId) {
        // 转发到 RootWebhookController 处理，以支持媒体下载和转换。
        // 这段同步执行「解析→落库→可能触发 AI→回复」，计时覆盖的就是完整入站链路。
        return timedInbound(() -> rootWebhookController.receiveMessageRoot(
                payload, authHeader, null, null, selfId, signature, null));
    }

    /**
     * 接收 NapCat 的消息推送 - webhook 路径，转发到 RootWebhookController 处理
     */
    @PostMapping("/webhook")
    public ResponseEntity<?> receiveMessage(
            @RequestBody String payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestHeader(value = "X-Self-ID", required = false) String selfId) {
        // 转发到 RootWebhookController 处理，以支持媒体下载和转换
        return timedInbound(() -> rootWebhookController.receiveMessageRoot(
                payload, authHeader, null, null, selfId, signature, null));
    }

    /** 入站链路计时：qqai.inbound（含落库、AI、回复的同步部分） */
    private ResponseEntity<?> timedInbound(java.util.function.Supplier<ResponseEntity<?>> call) {
        com.qqai.metrics.MetricsRecorder m = this.metrics;
        if (m == null) {
            return call.get();
        }
        io.micrometer.core.instrument.Timer.Sample sample = m.start();
        boolean ok = false;
        try {
            ResponseEntity<?> response = call.get();
            ok = response.getStatusCode().is2xxSuccessful();
            return response;
        }
        finally {
            m.stop(sample, "qqai.inbound", ok ? "ok" : "error");
        }
    }
}
