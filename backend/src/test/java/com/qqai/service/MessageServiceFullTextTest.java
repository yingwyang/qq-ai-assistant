package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import com.qqai.service.FullTextSearchSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MessageServiceFullTextTest {

    private MessageRepository repo;
    private MessageService service;
    private FullTextSearchSupport support;

    @BeforeEach
    void setUp() {
        repo = mock(MessageRepository.class);
        support = mock(FullTextSearchSupport.class);
        service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repo);
        ReflectionTestUtils.setField(service, "fullTextSearchSupport", support);
    }

    @Test
    void usesFullTextWhenAvailable() {
        when(support.isAvailable()).thenReturn(true);
        Message m = new Message(); m.setId(9L);
        when(repo.searchFullText(eq("g"), eq("\"关键词\""), eq(5))).thenReturn(List.of(m));

        List<Message> out = service.searchMessages("g", null, "关键词", 5);

        assertEquals(1, out.size());
        verify(repo).searchFullText("g", "\"关键词\"", 5);
        verify(repo, never()).findAll(any(org.springframework.data.jpa.domain.Specification.class), any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void fallsBackToLikeWhenFullTextUnavailable() {
        when(support.isAvailable()).thenReturn(false);
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of()));
        service.searchMessages("g", null, "关键词", 5);
        verify(repo, atLeastOnce()).findAll(any(org.springframework.data.jpa.domain.Specification.class), any(org.springframework.data.domain.Pageable.class));
        verify(repo, never()).searchFullText(anyString(), anyString(), anyInt());
    }
}
