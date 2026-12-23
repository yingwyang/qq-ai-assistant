package com.qqai.security;

import com.qqai.config.ProviderSettingsMigration;
import com.qqai.entity.UserSettings;
import com.qqai.repository.UserSettingsRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(showSql = false, properties = "app.secret-key=provider-settings-test-only")
@Import({SecretCipher.class, ProviderSettingsMigration.class})
class ProviderSettingsPersistenceTest {
    @Autowired UserSettingsRepository settings;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProviderSettingsMigration migration;

    @Test
    void migrationPreservesAllThreeFieldsAndDoesNotRewriteCiphertext() {
        var row = new UserSettings();
        row.setUserId("migration");
        settings.saveAndFlush(row);
        em.clear();
        String sql = "select providers,llm_api_key,astrbot_api_key from user_settings where id=?";
        jdbc.update("update user_settings set providers=?,llm_api_key=?,astrbot_api_key=? where id=?",
                "[]", "fixture-llm", "fixture-bot", row.getId());
        migration.run(null);
        var encrypted = jdbc.queryForMap(sql, row.getId());
        assertTrue(encrypted.values().stream().allMatch(v -> v.toString().startsWith("enc:v1:")));
        migration.run(null);
        assertEquals(encrypted, jdbc.queryForMap(sql, row.getId()));
        var read = settings.findById(row.getId()).orElseThrow();
        assertEquals("[]", read.getProviders());
        assertEquals("fixture-llm", read.getLlmApiKey());
        assertEquals("fixture-bot", read.getAstrbotApiKey());
        read.setLlmApiKey("updated");
        settings.saveAndFlush(read);
        em.clear();
        assertEquals("updated", settings.findById(row.getId()).orElseThrow().getLlmApiKey());
        assertTrue(jdbc.queryForMap(sql, row.getId()).values().stream()
                .allMatch(v -> v.toString().startsWith("enc:v1:")));
    }

    @Test
    void readsLegacyJsonAndEncryptsUpdatedSettings() {
        var row = new UserSettings();
        row.setUserId("fixture");
        settings.saveAndFlush(row);
        em.clear();
        String json = "[{\"name\":\"test\",\"apiKey\":\"fixture-key\"}]";
        jdbc.update("update user_settings set providers=? where id=?", json, row.getId());
        var legacy = settings.findById(row.getId()).orElseThrow();
        assertEquals(json, legacy.getProviders());
        String updated = json.replace("fixture-key", "new-fixture-key");
        legacy.setProviders(updated);
        settings.saveAndFlush(legacy);
        em.clear();
        String stored = jdbc.queryForObject("select providers from user_settings where id=?", String.class, row.getId());
        assertTrue(stored.startsWith("enc:v1:"));
        assertFalse(stored.contains("fixture-key"));
        assertEquals(updated, settings.findById(row.getId()).orElseThrow().getProviders());
        var wrongKey = new ProviderSettingsConverter(new SecretCipher("other-test-key", ""));
        assertThrows(IllegalStateException.class, () -> wrongKey.convertToEntityAttribute(stored));
    }
}
