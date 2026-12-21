package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.KbIndexService;
import com.qqai.kb.KbVectorSyncService;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下架链的接力点：逻辑归档标完后必须调用冷备；冷备抛异常不能把 2:00 的任务判成失败
 * （标记已经各自提交，冷备下轮还会重试）。
 */
class MessageArchiveServiceChainTest {

    private MessageRepository messageRepository;
    private MessageColdArchiveService coldArchiveService;
    private KbIndexService kbIndexService;
    private KbVectorSyncService kbVectorSyncService;
    private MessageArchiveService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        messageRepository = mock(MessageRepository.class);
        coldArchiveService = mock(MessageColdArchiveService.class);
        kbIndexService = mock(KbIndexService.class);
        kbVectorSyncService = mock(KbVectorSyncService.class);
        service = new MessageArchiveService();
        ReflectionTestUtils.setField(service, "messageRepository", messageRepository);
        ReflectionTestUtils.setField(service, "coldArchiveService", coldArchiveService);
        ReflectionTestUtils.setField(service, "kbIndexService", kbIndexService);
        ReflectionTestUtils.setField(service, "kbVectorSyncService", kbVectorSyncService);
        ReflectionTestUtils.setField(service, "archiveDaysBefore", 90);
        ReflectionTestUtils.setField(service, "archivePath", tempDir.toString());
    }

    @Test
    void archiveMarksRowsThenHandsOverToColdArchive() throws Exception {
        Message m = new Message();
        m.setId(1L);
        m.setMessageId("m-1");
        m.setGroupId("g");
        m.setUserQq("10001");
        m.setContent("hi");
        m.setSendTime(LocalDateTime.now().minusDays(200));
        when(messageRepository.findBySendTimeBeforeAndArchivedFalse(any(LocalDateTime.class)))
                .thenReturn(List.of(m));
        when(coldArchiveService.isEnabled()).thenReturn(true);

        service.archiveOldMessages();

        assertTrue(m.isArchived());
        verify(messageRepository).saveAll(List.of(m));
        verify(kbVectorSyncService).enqueueDeletes(List.of(1L));
        verify(kbIndexService).deleteByMessageIds(List.of(1L));
        verify(coldArchiveService).archiveAfterLogicalArchive();
        try (var files = Files.list(tempDir)) {
            assertEquals(1, files.count(), "应导出一份 JSONL");
        }
    }

    @Test
    void emptyBatchStillRunsChainForLeftovers() {
        when(messageRepository.findBySendTimeBeforeAndArchivedFalse(any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(coldArchiveService.isEnabled()).thenReturn(true);

        service.archiveOldMessages();

        verify(messageRepository, never()).saveAll(anyList());
        verify(coldArchiveService).archiveAfterLogicalArchive();
    }

    @Test
    void coldArchiveFailureDoesNotFailTheScheduledTask() {
        when(messageRepository.findBySendTimeBeforeAndArchivedFalse(any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(coldArchiveService.isEnabled()).thenReturn(true);
        when(coldArchiveService.archiveAfterLogicalArchive()).thenThrow(new IllegalStateException("冷表满"));

        assertDoesNotThrow(() -> service.archiveOldMessages());
    }

    @Test
    void vectorCleanupFailureDoesNotStopArchiveChain() {
        Message m = new Message();
        m.setId(2L);
        m.setMessageId("m-2");
        m.setGroupId("g");
        m.setUserQq("10001");
        m.setContent("bye");
        m.setSendTime(LocalDateTime.now().minusDays(200));
        when(messageRepository.findBySendTimeBeforeAndArchivedFalse(any(LocalDateTime.class)))
                .thenReturn(List.of(m));
        when(kbIndexService.deleteByMessageIds(anyList())).thenThrow(new IllegalStateException("db busy"));
        when(coldArchiveService.isEnabled()).thenReturn(true);

        assertDoesNotThrow(() -> service.archiveOldMessages());

        assertTrue(m.isArchived());
        verify(coldArchiveService).archiveAfterLogicalArchive();
    }
}
