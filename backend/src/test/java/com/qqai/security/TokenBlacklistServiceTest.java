package com.qqai.security;

import com.qqai.entity.TokenBlacklistEntry;
import com.qqai.repository.TokenBlacklistEntryRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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

    @Test
    @SuppressWarnings("unchecked")
    void invalidateWritesRedisKeyWithTokenTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        TokenBlacklistService svc = new TokenBlacklistService(jwtUtil, repository, redis, true);

        long expiresAt = System.currentTimeMillis() + 60_000;
        svc.invalidateJti("jti-r", expiresAt);

        verify(ops).set(eq("qqai:jwt:blacklist:jti-r"), eq("1"), any(Duration.class));
    }

    @Test
    void redisHitMakesOtherInstanceLogoutVisible() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.hasKey("qqai:jwt:blacklist:jti-other")).thenReturn(true);
        TokenBlacklistService svc = new TokenBlacklistService(jwtUtil, repository, redis, true);

        assertTrue(svc.isJtiBlacklisted("jti-other"), "本地未命中时 Redis 命中应判为黑名单");
        assertTrue(svc.isJtiBlacklisted("jti-other"));
        verify(redis, times(1)).hasKey("qqai:jwt:blacklist:jti-other");
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisFailureFallsBackToLocalBlacklist() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        doThrow(new RuntimeException("redis down")).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));
        TokenBlacklistService svc = new TokenBlacklistService(jwtUtil, repository, redis, true);

        svc.invalidateJti("jti-local", System.currentTimeMillis() + 60_000);
        assertTrue(svc.isJtiBlacklisted("jti-local"), "Redis 写失败时本地缓存仍生效");
        assertFalse(svc.isJtiBlacklisted("jti-other"), "Redis 读失败时按本地缓存判断");
    }

    @Test
    void redisWriteRecordsCommandTimer() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TokenBlacklistService svc = new TokenBlacklistService(jwtUtil, repository, redis, true, registry);

        svc.invalidateJti("jti-timer", System.currentTimeMillis() + 60_000);

        assertEquals(1L, registry.get("qqai.redis.command")
                .tag("component", "jwt-blacklist").tag("op", "write").timer().count());
        assertNull(registry.find("qqai.redis.fallback").tag("component", "jwt-blacklist").counter());
    }

    @Test
    void redisReadFailureRecordsFallbackMetrics() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TokenBlacklistService svc = new TokenBlacklistService(jwtUtil, repository, redis, true, registry);

        assertFalse(svc.isJtiBlacklisted("jti-metrics"));
        assertEquals(1.0, registry.get("qqai.redis.fallback")
                .tag("component", "jwt-blacklist").counter().count());
        assertEquals(1L, registry.get("qqai.redis.command")
                .tag("component", "jwt-blacklist").tag("op", "read").timer().count());
    }
}
