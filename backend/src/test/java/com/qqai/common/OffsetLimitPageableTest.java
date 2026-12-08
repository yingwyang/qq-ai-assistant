package com.qqai.common;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import static org.junit.jupiter.api.Assertions.*;

/** 偏移量与 LIMIT 必须解耦：page*limit 的乘算会吞行。 */
class OffsetLimitPageableTest {

    @Test
    void offsetAndLimitAreIndependent() {
        OffsetLimitPageable p = new OffsetLimitPageable(150, 51);

        assertEquals(150, p.getOffset());
        assertEquals(51, p.getPageSize());
        assertEquals(2, p.getPageNumber());   // 仅供日志；真实偏移由 getOffset 给出
        assertTrue(p.hasPrevious());
    }

    @Test
    void nextAdvancesByLimit() {
        OffsetLimitPageable p = new OffsetLimitPageable(0, 50);

        assertEquals(50, p.next().getOffset());
        assertEquals(0, p.next().previousOrFirst().getOffset());
        assertEquals(0, p.first().getOffset());
        assertFalse(p.hasPrevious());
    }

    @Test
    void withPageUsesExplicitLimit() {
        OffsetLimitPageable p = (OffsetLimitPageable) new OffsetLimitPageable(0, 50, Sort.unsorted()).withPage(3);

        assertEquals(150, p.getOffset());
        assertEquals(50, p.getPageSize());
    }

    @Test
    void rejectsNegativeOffsetAndZeroLimit() {
        assertThrows(IllegalArgumentException.class, () -> new OffsetLimitPageable(-1, 50));
        assertThrows(IllegalArgumentException.class, () -> new OffsetLimitPageable(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new OffsetLimitPageable(0, 50).withPage(-1));
    }
}
