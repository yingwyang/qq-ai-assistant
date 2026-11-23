package com.qqai.im.official;

import com.qqai.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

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
}
