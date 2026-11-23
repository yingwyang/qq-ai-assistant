package com.qqai.config;

import com.qqai.entity.UserOfficialBot;
import com.qqai.repository.UserOfficialBotRepository;
import com.qqai.security.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动时把历史明文的 AppSecret 就地加密（幂等）。
 * 已加密的跳过；失败只记日志，不影响启动。
 */
@Component
public class OfficialSecretMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OfficialSecretMigration.class);

    private final UserOfficialBotRepository repository;
    private final SecretCipher secretCipher;

    @Value("${app.secret-migrate-on-startup:true}")
    private boolean enabled;

    public OfficialSecretMigration(UserOfficialBotRepository repository, SecretCipher secretCipher) {
        this.repository = repository;
        this.secretCipher = secretCipher;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) return;
        try {
            List<UserOfficialBot> rows = repository.findAll();
            int migrated = 0;
            for (UserOfficialBot row : rows) {
                String secret = row.getAppSecret();
                if (secret == null || secret.isBlank() || secretCipher.isEncrypted(secret)) continue;
                row.setAppSecret(secretCipher.encrypt(secret));
                repository.save(row);
                migrated++;
            }
            if (migrated > 0) {
                log.info("官方机器人 AppSecret 明文迁移完成，共加密 {} 条", migrated);
            }
        } catch (Exception e) {
            log.warn("AppSecret 明文迁移失败（不影响启动，可稍后手工处理）: {}", e.getMessage());
        }
    }
}
