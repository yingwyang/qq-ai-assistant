package com.qqai.security;

import com.qqai.entity.TokenBlacklistEntry;
import com.qqai.repository.TokenBlacklistEntryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class TokenBlacklistServiceTest {

    private JwtUtil jwtUtil;
    private TokenBlacklistEntryRepository repository;
    private TokenBlacklistService service;

    @BeforeEach
    void setUp() {
        jwtUtil = mock(JwtUtil.class);
        when(jwtUtil.getExpirationTime()).thenReturn(86_400_000L);
        when(jwtUtil.getRememberMeExpirationTime()).thenReturn(2_592_000_000L);
        repository = mock(TokenBlacklistEntryRepository.class);
        service = new TokenBlacklistService(jwtUtil, repository);
    }

    @Test
    void invalidateWritesThroughToDatabase() {
        service.invalidateJti("jti-1", System.currentTimeMillis() + 60_000);
        assertTrue(service.isJtiBlacklisted("jti-1"));
        verify(repository).save(any(TokenBlacklistEntry.class));
    }

    @Test
    void databaseFailureDoesNotBreakMemoryBlacklist() {
        when(repository.save(any(TokenBlacklistEntry.class))).thenThrow(new RuntimeException("db down"));
        service.invalidateJti("jti-2", System.currentTimeMillis() + 60_000);
        assertTrue(service.isJtiBlacklisted("jti-2"));
    }

    @Test
    void loadRestoresUnExpiredEntriesAfterRestart() {
        long future = System.currentTimeMillis() + 60_000;
        when(repository.findByExpiresAtAfter(anyLong()))
                .thenReturn(List.of(new TokenBlacklistEntry("jti-restored", future)));

        service.loadFromDatabase();

        assertTrue(service.isJtiBlacklisted("jti-restored"));
    }

    @Test
    void unknownJtiIsNotBlacklisted() {
        assertFalse(service.isJtiBlacklisted("never-seen"));
        assertFalse(service.isJtiBlacklisted(null));
    }
}
