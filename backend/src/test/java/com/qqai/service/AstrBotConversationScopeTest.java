package com.qqai.service;

import com.qqai.entity.AstrBotConversation;
import com.qqai.repository.AstrBotConversationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AstrBotConversationScopeTest {

    private AstrBotConversationRepository repository;
    private AstrBotConversationService service;

    @BeforeEach
    void setUp() {
        repository = mock(AstrBotConversationRepository.class);
        service = new AstrBotConversationService();
        ReflectionTestUtils.setField(service, "conversationRepository", repository);
        when(repository.save(any(AstrBotConversation.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void sameConversationIdCanOnlyContinueWithinSameUserGroupAndReceiver() {
        AstrBotConversation existing = new AstrBotConversation();
        existing.setConversationId("conv_shared");
        existing.setUserId(7L);
        existing.setGroupId("1082243522");
        existing.setSelfQq("2488130337");
        when(repository.findByConversationId("conv_shared")).thenReturn(Optional.of(existing));

        AstrBotConversation same = service.getOrCreateConversation(
                "conv_shared", 7L, "1082243522", "2488130337", null, null, "default");
        assertSame(existing, same);

        AstrBotConversation otherReceiver = service.getOrCreateConversation(
                "conv_shared", 7L, "1082243522", "3649735451", null, null, "default");
        assertNotSame(existing, otherReceiver, "同登录用户切到另一接收账号不得续用旧会话");
        assertEquals("3649735451", otherReceiver.getSelfQq());
        assertEquals("1082243522", otherReceiver.getGroupId());
        assertEquals(7L, otherReceiver.getUserId());

        AstrBotConversation otherGroup = service.getOrCreateConversation(
                "conv_shared", 7L, "999999", "2488130337", null, null, "default");
        assertNotSame(existing, otherGroup, "同账号换群也不得续用旧群会话");
        assertEquals("999999", otherGroup.getGroupId());

        AstrBotConversation otherUser = service.getOrCreateConversation(
                "conv_shared", 8L, "1082243522", "2488130337", null, null, "default");
        assertNotSame(existing, otherUser);
        assertEquals(8L, otherUser.getUserId());
    }

    @Test
    void legacyConversationWithoutReceiverIsNeverClaimedByAnAccount() {
        AstrBotConversation legacy = new AstrBotConversation();
        legacy.setConversationId("conv_legacy");
        legacy.setUserId(7L);
        legacy.setGroupId("1082243522");
        legacy.setSelfQq(null);
        when(repository.findByConversationId("conv_legacy")).thenReturn(Optional.of(legacy));

        AstrBotConversation created = service.getOrCreateConversation(
                "conv_legacy", 7L, "1082243522", "2488130337", null, null, "default");

        assertNotSame(legacy, created);
        assertEquals("2488130337", created.getSelfQq());
        assertNull(legacy.getSelfQq(), "旧行保持未归属，不原地猜测或覆盖");
        verify(repository).save(any(AstrBotConversation.class));
    }

    @Test
    void newConversationPersistsReceiverAndQueriesNeverUseUnscopedLists() {
        AstrBotConversation own = new AstrBotConversation();
        when(repository.findByUserIdAndGroupIdAndSelfQqAndArchivedFalseOrderByTimeUpdatedDesc(
                7L, "1082243522", "2488130337")).thenReturn(List.of(own));

        List<AstrBotConversation> listed = service.getAccountConversations(7L, "1082243522", "2488130337");
        assertSame(own, listed.get(0));
        verify(repository).findByUserIdAndGroupIdAndSelfQqAndArchivedFalseOrderByTimeUpdatedDesc(
                7L, "1082243522", "2488130337");
        verify(repository, never()).findByGroupIdOrderByTimeUpdatedDesc(any(), any());

        service.createConversation(7L, "1082243522", "3649735451", null, "登录昵称", "标题", "default");
        ArgumentCaptor<AstrBotConversation> saved = ArgumentCaptor.forClass(AstrBotConversation.class);
        verify(repository).save(saved.capture());
        assertEquals("3649735451", saved.getValue().getSelfQq());
        assertEquals(7L, saved.getValue().getUserId());
    }
}
