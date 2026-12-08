package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.service.MessageReactionService;
import com.qqai.service.MessageService;
import com.qqai.service.OfficialBindingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * /messages/group/{id}/paged 的分页偏移必须等于 page*size。
 * 回归点：默认分支为了多取 1 条判断 hasMore，把 LIMIT 写成了 size+1；若同时用
 * PageRequest.of(page, size+1)，偏移量会变成 page*(size+1)，每页丢 1 条。
 */
class MessageControllerPagedOffsetTest {

    private MessageController controller;
    private MessageService messageService;

    @BeforeEach
    void setUp() throws Exception {
        controller = new MessageController();
        SecurityHelper securityHelper = mock(SecurityHelper.class);
        OfficialBindingService officialBindingService = mock(OfficialBindingService.class);
        messageService = mock(MessageService.class);
        MessageReactionService reactionService = mock(MessageReactionService.class);

        when(securityHelper.getCurrentUserId()).thenReturn(2L);
        when(securityHelper.getCurrentUserQqBindings()).thenReturn(List.of("2488130337"));
        when(securityHelper.hasOwnerQqAccess(anyString(), anyList())).thenReturn(true);
        when(officialBindingService.hasAccess(anyLong(), anyString())).thenReturn(false);
        when(messageService.getMessagesByGroupIdPagedAndUserQqList(anyString(), anyList(), any()))
                .thenReturn(List.of());
        when(reactionService.summaryFor(anyCollection())).thenReturn(java.util.Map.of());

        inject("securityHelper", securityHelper);
        inject("officialBindingService", officialBindingService);
        inject("messageService", messageService);
        inject("reactionService", reactionService);
    }

    @Test
    void defaultBranchKeepsOffsetOnPageBoundary() {
        controller.getMessagesByGroupIdPaged("697381755", 3, 50, null, false);

        Pageable used = capturePageable();
        assertEquals(150, used.getOffset(), "偏移必须是 page*size");
        assertEquals(51, used.getPageSize(), "本页条数是 size+1（多取一条判 hasMore）");
    }

    @Test
    void withTotalBranchUsesSameOffsetWithoutExtraRow() {
        controller.getMessagesByGroupIdPaged("697381755", 3, 50, null, true);

        Pageable used = capturePageable();
        assertEquals(150, used.getOffset());
        assertEquals(50, used.getPageSize());
    }

    @Test
    void negativePageIsRejected() {
        var resp = controller.getMessagesByGroupIdPaged("697381755", -1, 50, null, false);

        assertEquals(400, resp.getStatusCode().value());
        verify(messageService, never()).getMessagesByGroupIdPagedAndUserQqList(anyString(), anyList(), any());
    }

    private Pageable capturePageable() {
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(messageService).getMessagesByGroupIdPagedAndUserQqList(anyString(), anyList(), captor.capture());
        return captor.getValue();
    }

    private void inject(String name, Object value) throws Exception {
        Field f = MessageController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(controller, value);
    }
}
