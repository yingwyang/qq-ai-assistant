package com.qqai.im.official;

import org.junit.jupiter.api.Test;

import static com.qqai.im.official.OfficialTextRecallService.Result.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OfficialTextRecallServiceTest {
    private final OfficialBotGateway gateway = mock(OfficialBotGateway.class);
    private final OfficialTextRecallService service = new OfficialTextRecallService(gateway);

    @Test
    void onlyOriginalSenderAndGroupCanClaimReceiptOnce() {
        var receipt = service.register(7L, "G1", "out-1");
        assertEquals(60, receipt.validForSeconds());
        assertEquals(UNAVAILABLE, service.recall(8L, "G1", receipt.id()));
        assertEquals(UNAVAILABLE, service.recall(7L, "G2", receipt.id()));
        assertEquals(UNAVAILABLE, service.recall(7L, "G1", "out-1"));
        verifyNoInteractions(gateway);
        when(gateway.recallGroupText("G1", "out-1")).thenReturn(true);
        assertEquals(RECALLED, service.recall(7L, "G1", receipt.id()));
        assertEquals(UNAVAILABLE, service.recall(7L, "G1", receipt.id()));
        verify(gateway, times(1)).recallGroupText("G1", "out-1");
    }

    @Test
    void missingIdOrUnconfirmedDeletionCannotReportSuccess() {
        assertNull(service.register(7L, "G1", null));
        assertNull(service.register(7L, "G1", " "));
        var receipt = service.register(7L, "G1", "out-2");
        assertEquals(UNCONFIRMED, service.recall(7L, "G1", receipt.id()));
        assertEquals(UNAVAILABLE, service.recall(7L, "G1", receipt.id()));
    }
}
