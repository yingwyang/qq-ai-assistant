package com.qqai.im.official;

import com.qqai.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OfficialReplySequencerTest {

    private OfficialReplySequencer sequencer;

    @BeforeEach
    void setUp() {
        sequencer = new OfficialReplySequencer();
    }

    @Test
    void sameSourceIncrements() {
        assertEquals(1, sequencer.next("g1", "m1"));
        assertEquals(2, sequencer.next("g1", "m1"));
        assertEquals(3, sequencer.next("g1", "m1"));
    }

    @Test
    void differentSourceIsIndependent() {
        assertEquals(1, sequencer.next("g1", "m1"));
        assertEquals(1, sequencer.next("g1", "m2"));
        assertEquals(1, sequencer.next("g2", "m1"));
    }

    @Test
    void blankSourceAlwaysOne() {
        assertEquals(1, sequencer.next("g1", null));
        assertEquals(1, sequencer.next("g1", ""));
    }

    @Test
    void exceedingLimitThrows() {
        for (int i = 1; i <= 5; i++) {
            assertEquals(i, sequencer.next("g1", "m1"));
        }
        BizException ex = assertThrows(BizException.class, () -> sequencer.next("g1", "m1"));
        assertEquals(429, ex.getCode());
    }

    @Test
    void redisPathAllocatesSequence() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(), anyList(), any())).thenReturn(1L, 2L, 3L);
        OfficialReplySequencer seq = new OfficialReplySequencer(redis, true);

        assertEquals(1, seq.next("g1", "m1"));
        assertEquals(2, seq.next("g1", "m1"));
        assertEquals(3, seq.next("g1", "m1"));
    }

    @Test
    void redisPathEnforcesLimit() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(), anyList(), any())).thenReturn(6L);
        OfficialReplySequencer seq = new OfficialReplySequencer(redis, true);

        BizException ex = assertThrows(BizException.class, () -> seq.next("g1", "m1"));
        assertEquals(429, ex.getCode());
    }

    @Test
    void redisFailureFallsBackToMemory() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(), anyList(), any())).thenThrow(new RuntimeException("redis down"));
        OfficialReplySequencer seq = new OfficialReplySequencer(redis, true);

        assertEquals(1, seq.next("g1", "m1"));
        assertEquals(2, seq.next("g1", "m1"));
        assertEquals(1, seq.next("g1", "m2"));
    }

    @Test
    void blankSourceSkipsRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        OfficialReplySequencer seq = new OfficialReplySequencer(redis, true);

        assertEquals(1, seq.next("g1", ""));
        verifyNoInteractions(redis);
    }
}
