package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.entity.MessageEmbedding;
import com.qqai.repository.MessageEmbeddingRepository;
import com.qqai.repository.MessageRepository;
import com.qqai.service.MessageQueueService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbIndexServiceTest {

    private final KbProperties properties = new KbProperties();

    @Test
    void indexesShortMessageOnceThenSkipsUnchanged() {
        MessageRepository messageRepository = mock(MessageRepository.class);
        MessageEmbeddingRepository embeddingRepository = mock(MessageEmbeddingRepository.class);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        MessageQueueService queueService = mock(MessageQueueService.class);
        properties.getEmbedding().setDim(3);

        Message message = new Message();
        message.setId(7L);
        message.setGroupId("123");
        message.setContent("部署方案定了，走 Docker");
        message.setSendTime(LocalDateTime.now());
        when(messageRepository.findById(7L)).thenReturn(Optional.of(message));
        when(embeddingRepository.findByMessageIdOrderByChunkIndexAsc(7L)).thenReturn(List.of());
        when(embeddingRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(client.embed(anyList())).thenReturn(List.of(new float[]{0.1f, 0.2f, 0.3f}));
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);

        KbIndexService service = new KbIndexService(messageRepository, embeddingRepository,
                client, properties, queueService);
        ReflectionTestUtils.setField(service, "qdrantVectorStore", qdrant);

        String first = service.indexMessage(7L);
        assertEquals("indexed:1", first);
        verify(embeddingRepository).saveAll(anyList());
        verify(qdrant).upsertMessage(eq(message), anyList(), anyList());

        // 第二次：库中已有同 hash 的切片 → 跳过，不再调 embedding
        MessageEmbedding existing = new MessageEmbedding();
        existing.setContentHash(KbIndexService.sha256("部署方案定了，走 Docker"));
        when(embeddingRepository.findByMessageIdOrderByChunkIndexAsc(7L)).thenReturn(List.of(existing));
        String second = service.indexMessage(7L);
        assertEquals("skipped", second);
        verify(client, org.mockito.Mockito.times(1)).embed(anyList());
        verify(qdrant, times(1)).upsertMessage(eq(message), anyList(), anyList());
    }

    @Test
    void deletedMessageIsSkippedAndEmbeddingRemoved() {
        MessageRepository messageRepository = mock(MessageRepository.class);
        MessageEmbeddingRepository embeddingRepository = mock(MessageEmbeddingRepository.class);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        properties.setEnabled(true);
        Message deleted = new Message();
        deleted.setId(8L);
        deleted.setDeleted(true);
        when(messageRepository.findById(8L)).thenReturn(Optional.of(deleted));
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);

        KbIndexService service = new KbIndexService(messageRepository, embeddingRepository,
                client, properties, mock(MessageQueueService.class));
        ReflectionTestUtils.setField(service, "qdrantVectorStore", qdrant);

        assertEquals("skipped", service.indexMessage(8L));
        verify(embeddingRepository).deleteByMessageId(8L);
        verify(qdrant).deleteByMessageId(8L);
        verify(client, never()).embed(anyList());
    }

    @Test
    void mediaMessageIsSkipped() {
        MessageRepository messageRepository = mock(MessageRepository.class);
        MessageEmbeddingRepository embeddingRepository = mock(MessageEmbeddingRepository.class);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        Message image = new Message();
        image.setId(9L);
        image.setMessageType(Message.MessageType.IMAGE);
        image.setContent("/images/images/g/2026/a.jpg");
        when(messageRepository.findById(9L)).thenReturn(Optional.of(image));

        KbIndexService service = new KbIndexService(messageRepository, embeddingRepository,
                client, properties, mock(MessageQueueService.class));

        assertEquals("skipped", service.indexMessage(9L));
        verify(embeddingRepository).deleteByMessageId(9L);
        verify(client, never()).embed(anyList());
    }

    @Test
    void disabledServiceSkipsEverything() {
        properties.setEnabled(false);
        KbIndexService service = new KbIndexService(mock(MessageRepository.class),
                mock(MessageEmbeddingRepository.class), mock(KbEmbeddingClient.class),
                properties, mock(MessageQueueService.class));

        assertEquals("skipped", service.indexMessage(1L));
        assertEquals(0, service.reindex("123", null, null, 10));
    }

    @Test
    void bulkDeleteSplitsMessagesIntoBoundedBatches() {
        MessageEmbeddingRepository embeddingRepository = mock(MessageEmbeddingRepository.class);
        when(embeddingRepository.deleteByMessageIdIn(anyCollection())).thenReturn(1);
        KbIndexService service = new KbIndexService(mock(MessageRepository.class), embeddingRepository,
                mock(KbEmbeddingClient.class), properties, mock(MessageQueueService.class));
        List<Long> ids = LongStream.rangeClosed(1, 501).boxed().toList();

        assertEquals(2, service.deleteByMessageIds(ids));
        verify(embeddingRepository, times(2)).deleteByMessageIdIn(anyCollection());
    }
}
