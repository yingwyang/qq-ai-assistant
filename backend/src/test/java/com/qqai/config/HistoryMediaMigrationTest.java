package com.qqai.config;

import com.qqai.repository.MessageRepository;
import com.qqai.service.MediaDownloadService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class HistoryMediaMigrationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(HistoryMediaMigration.class);

    @Test
    void migrationRemainsEnabledByDefault() {
        context.withBean(MessageRepository.class, () -> mock(MessageRepository.class))
                .withBean(MediaDownloadService.class, () -> mock(MediaDownloadService.class))
                .run(ctx -> assertThat(ctx).hasSingleBean(HistoryMediaMigration.class));
    }

    @Test
    void disabledMigrationDoesNotRegisterTheStartupRunner() {
        context.withPropertyValues("app.history-media-migration.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(HistoryMediaMigration.class));
    }
}
