package com.qqai.im.official;

import org.springframework.stereotype.Component;

/**
 * 官方机器人「实际显示名」的共享持有者。
 *
 * <p>QQ 开放平台上改机器人昵称后，DB 里用户填的 bot_name 不会自动跟着变，
 * 但 READY 事件会下发真实昵称。网关在 READY 时写入这里，落库/展示统一读它，
 * 避免网页一直显示旧名字（如改名后仍显示「爱莉希雅」）。</p>
 */
@Component
public class OfficialBotIdentity {

    private volatile String actualName = "";

    /** READY 下发的真实昵称；空串表示未知。 */
    public String actualName() {
        return actualName;
    }

    public void setActualName(String name) {
        if (name != null && !name.isBlank()) {
            this.actualName = name.trim();
        }
    }

    /** 展示名：优先真实昵称，其次调用方给的兜底。 */
    public String displayName(String fallback) {
        String name = actualName;
        if (name != null && !name.isBlank()) return name;
        return fallback == null || fallback.isBlank() ? "官方机器人" : fallback;
    }
}
