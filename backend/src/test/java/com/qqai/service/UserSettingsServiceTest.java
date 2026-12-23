package com.qqai.service;

import com.qqai.entity.UserSettings;
import com.qqai.repository.UserSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserSettingsServiceTest {
    private final UserSettingsService service = new UserSettingsService();
    private final UserSettingsRepository repository = mock(UserSettingsRepository.class);
    private final UserSettings settings = new UserSettings();
    private final String masked = """
            [{"name":"default","apiKey":"****","baseUrl":"https://example.org"}]
            """;

    @BeforeEach
    void init() {
        ReflectionTestUtils.setField(service, "userSettingsRepository", repository);
        when(repository.findByUserId("2")).thenReturn(Optional.of(settings));
    }

    private void save(String providers) {
        service.saveSettings("2", null, null, null, null, null, null, providers);
    }

    @Test
    void legacyMaskSurvivesMigrationAndAnotherSave() {
        settings.setLlmBaseUrl("https://example.org");
        settings.setLlmApiKey("fixture");
        settings.setLlmModel("default/current");
        save(masked);
        settings.setLlmApiKey(null);
        save(masked);
        assertEquals("fixture", UserSettingsService.providerEntries(settings).get(0).get("apiKey"));
        assertEquals("default/current", settings.getLlmModel());
    }

    @Test
    void invalidOrUnmatchedEntriesCannotOverwriteSavedData() {
        settings.setProviders(masked.replace("****", "fixture"));
        assertThrows(IllegalArgumentException.class, () -> save(masked.replace("example.org", "example.net")));
        assertThrows(IllegalArgumentException.class, () -> save(masked.replace("default", "other")));
        assertThrows(IllegalArgumentException.class, () -> save("[{\"name\":\"a b\"},{\"name\":\"A-B\"}]"));
        settings.setProviders("bad-data");
        assertThrows(IllegalArgumentException.class, () -> save("[]"));
        verify(repository, never()).save(any());
    }
}
