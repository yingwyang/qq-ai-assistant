package com.qqai.service;

import com.qqai.entity.GroupReadState;
import com.qqai.repository.GroupReadStateRepository;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 已读锚点：滚到底上报的最后一条消息要原样落库，缺失时才回退到群的最后一条。 */
class MessageServiceReadStateTest {

    private MessageRepository messageRepository;
    private GroupReadStateRepository readStateRepository;
    private MessageService service;

    @BeforeEach
    void setUp() throws Exception {
        messageRepository = mock(MessageRepository.class);
        readStateRepository = mock(GroupReadStateRepository.class);
        service = new MessageService();
        inject("messageRepository", messageRepository);
        inject("groupReadStateRepository", readStateRepository);
    }

    private void inject(String name, Object value) throws Exception {
        Field field = MessageService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    @Test
    void clientAnchorIsStoredAsIs() {
        assertTrue(service.markGroupAsRead(2L, "1082243522", 4321L, 1700000000123L));

        verify(readStateRepository).upsertReadState(eq(2L), eq("1082243522"),
                any(LocalDateTime.class), eq(4321L), eq(1700000000123L));
        verify(messageRepository, never()).findMaxIdByGroupId(anyString());
        verify(messageRepository, never()).findLastMessageTime(anyString());
    }

    @Test
    void missingAnchorFallsBackToGroupTail() {
        when(messageRepository.findMaxIdByGroupId("1082243522")).thenReturn(9876L);
        when(messageRepository.findLastMessageTime("1082243522")).thenReturn(1700000009999L);

        assertTrue(service.markGroupAsRead(2L, "1082243522", null, null));

        verify(readStateRepository).upsertReadState(eq(2L), eq("1082243522"),
                any(LocalDateTime.class), eq(9876L), eq(1700000009999L));
    }

    @Test
    void zeroAnchorIsTreatedAsMissing() {
        when(messageRepository.findMaxIdByGroupId("1082243522")).thenReturn(555L);
        when(messageRepository.findLastMessageTime("1082243522")).thenReturn(1700000000555L);

        assertTrue(service.markGroupAsRead(2L, "1082243522", 0L, 0L));

        verify(readStateRepository).upsertReadState(eq(2L), eq("1082243522"),
                any(LocalDateTime.class), eq(555L), eq(1700000000555L));
    }

    @Test
    void blankGroupIsRejected() {
        assertFalse(service.markGroupAsRead(2L, "", 1L, 1L));
        verifyNoInteractions(readStateRepository);
    }

    @Test
    void repositoryFailureDoesNotThrow() {
        doThrow(new IllegalStateException("db down"))
                .when(readStateRepository).upsertReadState(anyLong(), anyString(), any(), anyLong(), anyLong());

        assertFalse(service.markGroupAsRead(2L, "1082243522", 1L, 2L));
    }

    @Test
    void readStateIsReadBackWithAnchor() {
        GroupReadState state = new GroupReadState();
        state.setLastSeenMessageId(77L);
        state.setLastSeenRecvMs(1700000000077L);
        when(readStateRepository.findByUserIdAndGroupId(2L, "1082243522")).thenReturn(Optional.of(state));

        GroupReadState got = service.getGroupReadState(2L, "1082243522");

        assertNotNull(got);
        assertEquals(77L, got.getLastSeenMessageId());
        assertEquals(1700000000077L, got.getLastSeenRecvMs());
        assertNull(service.getGroupReadState(2L, " "));
        assertNull(service.getGroupReadState(null, "1082243522"));
    }

    @Test
    void unreadCountUsesAnchorAndAccount() {
        GroupReadState state = new GroupReadState();
        state.setLastSeenMessageId(9L);
        state.setLastSeenRecvMs(1700000000009L);
        when(readStateRepository.findByUserIdAndGroupId(2L, "1082243522")).thenReturn(Optional.of(state));
        when(messageRepository.countUnreadSinceForAccount("1082243522", 1700000000009L, "2488130337"))
                .thenReturn(12L);

        assertEquals(12L, service.countUnreadAfterAnchor(2L, "1082243522", "2488130337"));
    }

    @Test
    void unreadCountWithoutReadStateIsZero() {
        when(readStateRepository.findByUserIdAndGroupId(2L, "1082243522")).thenReturn(Optional.empty());

        assertEquals(0L, service.countUnreadAfterAnchor(2L, "1082243522", "2488130337"));
        verify(messageRepository, never()).countUnreadSinceForAccount(anyString(), anyLong(), any());
    }

    @Test
    void blankAccountCountsAcrossAccounts() {
        GroupReadState state = new GroupReadState();
        state.setLastSeenRecvMs(1700000000009L);
        when(readStateRepository.findByUserIdAndGroupId(2L, "1082243522")).thenReturn(Optional.of(state));
        when(messageRepository.countUnreadSinceForAccount("1082243522", 1700000000009L, null)).thenReturn(5L);

        assertEquals(5L, service.countUnreadAfterAnchor(2L, "1082243522", "  "));
    }
}
