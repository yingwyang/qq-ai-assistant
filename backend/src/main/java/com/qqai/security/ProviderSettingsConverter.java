package com.qqai.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** 账号提供商列表整体加密，旧版 JSON 在下次写入时升级。 */
@Converter
public class ProviderSettingsConverter implements AttributeConverter<String, String> {
    private final String context;
    private final SecretCipher cipher;

    public ProviderSettingsConverter(SecretCipher cipher) {
        this(cipher, "providers");
    }

    private ProviderSettingsConverter(SecretCipher cipher, String field) {
        this.cipher = cipher;
        this.context = "user_settings." + field + ":";
    }

    @Converter
    public static class LlmKey extends ProviderSettingsConverter {
        public LlmKey(SecretCipher cipher) {
            super(cipher, "llm_api_key");
        }
    }

    @Converter
    public static class AstrBotKey extends ProviderSettingsConverter {
        public AstrBotKey(SecretCipher cipher) {
            super(cipher, "astrbot_api_key");
        }
    }

    @Override
    public String convertToDatabaseColumn(String value) {
        if (value == null || value.isBlank()) return value;
        return cipher.encrypt(context + value);
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        if (!cipher.isEncrypted(stored)) return stored;
        String decoded = cipher.decrypt(stored);
        if (decoded == null || !decoded.startsWith(context)) {
            throw new IllegalStateException("无法解密提供商配置，请检查应用加密密钥");
        }
        return decoded.substring(context.length());
    }
}
