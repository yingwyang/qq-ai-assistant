package com.qqai.common;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * OneBot 11 的 X-Signature 校验。
 *
 * <p>SnowLuma 这类实现不把 accessToken 放在 Authorization 头，而是用它对请求体做
 * HMAC-SHA1，放在 `X-Signature: sha1=<hex>`。只校验 Bearer token 会把它们全部拒掉。</p>
 */
public final class OneBotSignature {

    private OneBotSignature() {
    }

    /** 计算 `sha1=<hex>`，便于测试与排障。 */
    public static String sign(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("sha1=");
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("OneBot 签名计算失败", e);
        }
    }

    /** 常量时间比较，header 允许带或不带 `sha1=` 前缀。 */
    public static boolean verify(String secret, String payload, String signatureHeader) {
        if (secret == null || secret.isBlank() || payload == null || signatureHeader == null) {
            return false;
        }
        String expected = sign(secret, payload);
        String actual = signatureHeader.trim();
        if (!actual.startsWith("sha1=")) {
            actual = "sha1=" + actual;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
