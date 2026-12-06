package com.qqai.service;

import com.qqai.repository.GroupReadStateRepository;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 清红点（seen）：只 UPDATE last_read_time，不能碰「上次看到」锚点。 */
class MessageServiceSeenTest {

    private GroupReadStateRepository readStateRepository;
    private MessageService service;

    @BeforeEach
    void setUp() throws Exception {
        readStateRepository = mock(GroupReadStateRepository.class);
        service = new MessageService();
        inject("groupReadStateRepository", readStateRepository);
        inject("messageRepository", mock(MessageRepository.class));
    }

    private void inject(String name, Object value) throws Exception {
        Field field = MessageService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    @Test
    void touchesOnlyReadTimeWhenRowExists() {
        when(readStateRepository.touchReadTime(eq(2L), eq("1121567934"), any(LocalDateTime.class)))
                .thenReturn(1);

        assertTrue(service.markGroupSeen(2L, "1121567934"));

        verify(readStateRepository).touchReadTime(eq(2L), eq("1121567934"), any(LocalDateTime.class));
        verify(readStateRepository, never()).upsertReadState(anyLong(), anyString(), any(), any(), any());
        verify(readStateRepository, never()).findByUserIdAndGroupId(anyLong(), anyString());
    }

    @Test
    void insertsNullAnchorWhenNoRecord() {
        when(readStateRepository.touchReadTime(eq(2L), eq("1121567934"), any(LocalDateTime.class)))
                .thenReturn(0);

        assertTrue(service.markGroupSeen(2L, "1121567934"));

        verify(readStateRepository).upsertReadState(eq(2L), eq("1121567934"),
                any(LocalDateTime.class), isNull(), isNull());
    }

    @Test
    void blankGroupIsRejected() {
        assertFalse(service.markGroupSeen(2L, ""));
        assertFalse(service.markGroupSeen(null, "1121567934"));
        verifyNoInteractions(readStateRepository);
    }

    @Test
    void repositoryFailureDoesNotThrow() {
        when(readStateRepository.touchReadTime(anyLong(), anyString(), any()))
                .thenThrow(new IllegalStateException("db down"));

        assertFalse(service.markGroupSeen(2L, "1121567934"));
    }
}
