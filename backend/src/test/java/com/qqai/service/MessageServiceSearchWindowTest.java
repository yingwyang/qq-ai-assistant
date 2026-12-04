package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MessageServiceSearchWindowTest {

    private MessageRepository repo;
    private MessageService service;

    @BeforeEach
    void setUp() {
        repo = mock(MessageRepository.class);
        service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repo);
    }

    private Message msg(long id) {
        Message m = new Message();
        m.setId(id);
        return m;
    }

    @Test
    void returnsRecentWindowWhenEnoughHits() {
        when(repo.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(msg(1), msg(2))));
        List<Message> out = service.searchMessages("g", null, "kw", 2);
        assertEquals(2, out.size());
        verify(repo, times(1)).findAll(any(Specification.class), any(Pageable.class));
    }

    @Test
    void fallsBackToFullScanWhenWindowTooFew() {
        when(repo.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(new ArrayList<>(List.of(msg(1)))))
                .thenReturn(new PageImpl<>(List.of(msg(1), msg(2))));
        List<Message> out = service.searchMessages("g", null, "kw", 2);
        assertEquals(2, out.size());
        verify(repo, times(2)).findAll(any(Specification.class), any(Pageable.class));
    }
}
