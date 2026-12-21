package com.qqai.kb;

import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class KbEmbeddingWarmupServiceTest {

    @Test
    void warmsEmbeddingOnceWhenEnabled() {
        KbProperties properties = new KbProperties();
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);

        new KbEmbeddingWarmupService(properties, client, Runnable::run).warmupOnStartup();

        verify(client).warmup();
    }

    @Test
    void skipsWarmupWhenDisabled() {
        KbProperties properties = new KbProperties();
        properties.getEmbedding().setWarmupOnStart(false);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);

        new KbEmbeddingWarmupService(properties, client, Runnable::run).warmupOnStartup();

        verify(client, never()).warmup();
    }
}
