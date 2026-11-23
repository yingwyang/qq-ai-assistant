package com.qqai.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 敏感字段（官方机器人 AppSecret）的静态加密。
 *
 * <p>密文格式：`enc:v1:` + Base64(12 字节 IV + GCM 密文)。没有前缀的视为历史明文，
 * 读取时原样返回，由迁移任务逐步加密，避免升级瞬间读不出凭证。</p>
 *
 * <p>密钥优先级：`app.secret-key`（建议 32 字节随机串）→ 回退 `jwt.secret` 的 SHA-256。
 * 两者都为空时启动会失败（SecurityPropertiesValidator 已要求 jwt.secret）。</p>
 */
@Component
public class SecretCipher {

    private static final Logger log = LoggerFactory.getLogger(SecretCipher.class);

    private static final String PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(@Value("${app.secret-key:}") String appSecretKey,
                        @Value("${jwt.secret:}") String jwtSecret) {
        String material = (appSecretKey != null && !appSecretKey.isBlank()) ? appSecretKey : jwtSecret;
        if (material == null || material.isBlank()) {
            throw new IllegalStateException("SecretCipher 需要 app.secret-key 或 jwt.secret 才能初始化");
        }
        this.key = new SecretKeySpec(sha256(material), "AES");
    }

    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 加密；空值原样返回，已加密的幂等返回。 */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) return plaintext;
        if (isEncrypted(plaintext)) return plaintext;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("敏感字段加密失败", e);
        }
    }

    /**
     * 解密；历史明文原样返回（便于平滑迁移）。
     * 密文损坏时返回空串并记日志，避免整个配置读取链路被一条坏数据打断。
     */
    public String decrypt(String value) {
        if (value == null || value.isBlank()) return value;
        if (!isEncrypted(value)) return value;
        try {
            byte[] raw = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (raw.length <= IV_BYTES) return "";
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(raw, 0, iv, 0, IV_BYTES);
            byte[] body = new byte[raw.length - IV_BYTES];
            System.arraycopy(raw, IV_BYTES, body, 0, body.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("敏感字段解密失败（可能是密钥变更或数据损坏）: {}", e.getMessage());
            return "";
        }
    }

    private static byte[] sha256(String material) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("无法派生加密密钥", e);
        }
    }
}
