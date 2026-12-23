package com.qqai.config;

import com.qqai.security.ProviderSettingsConverter;
import com.qqai.security.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 直接读列以区分历史明文和已加密值。只更新锁定的旧记录，不改变用户设置时间。 */
@Component
@ConditionalOnProperty(name = "app.secret-migrate-on-startup", matchIfMissing = true)
public class ProviderSettingsMigration implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ProviderSettingsMigration.class);
    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;

    public ProviderSettingsMigration(JdbcTemplate jdbc, SecretCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int changed = migrate("providers", new ProviderSettingsConverter(cipher))
                + migrate("llm_api_key", new ProviderSettingsConverter.LlmKey(cipher))
                + migrate("astrbot_api_key", new ProviderSettingsConverter.AstrBotKey(cipher));
        if (changed > 0) log.info("已加密账号提供商配置及旧版密钥，共 {} 个字段", changed);
    }

    private record Legacy(long id, String value) {}

    private int migrate(String column, ProviderSettingsConverter converter) {
        // 列名仅来自上方三个常量。分页读取，避免一次加载所有账号的提供商列表。
        long cursor = 0;
        int count = 0;
        while (true) {
            List<Legacy> rows = jdbc.query("SELECT id, " + column + " FROM user_settings WHERE id > ? AND "
                            + column + " <> '' AND " + column + " NOT LIKE 'enc:v1:%' ORDER BY id LIMIT 100 FOR UPDATE",
                    (rs, n) -> new Legacy(rs.getLong(1), rs.getString(2)), cursor);
            if (rows.isEmpty()) return count;
            for (Legacy row : rows) {
                cursor = row.id();
                if (row.value().isBlank()) continue;
                String encrypted = converter.convertToDatabaseColumn(row.value());
                if (!cipher.isEncrypted(encrypted) || !row.value().equals(converter.convertToEntityAttribute(encrypted))) {
                    throw new IllegalStateException("账号密钥加密校验失败，已中止迁移");
                }
                count += jdbc.update("UPDATE user_settings SET " + column + " = ? WHERE id = ?", encrypted, row.id());
            }
        }
    }
}
