package com.qqai.component;

import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ComponentBootStarterTest {

    @Test
    void applicationReadySubmitsAndRunsBootComponentCheck() {
        ComponentOrchestrator orchestrator = mock(ComponentOrchestrator.class);
        ComponentProperties properties = new ComponentProperties();
        properties.setBootStartDelayMs(0);
        ComponentBootStarter starter = new ComponentBootStarter(orchestrator, properties, Runnable::run);

        starter.onApplicationReady();

        verify(orchestrator).startBootComponentsIfNotRunning();
    }
}
