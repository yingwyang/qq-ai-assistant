package com.qqai.im.official;

import com.qqai.exception.BizException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 官方 msg_seq 真实 Redis 集成测试（默认不跑，需 -Dqqai.redis.live=true）。
 * 验证 Lua INCR+EXPIRE、键值、TTL 与第 6 次 429 语义；测试键执行前后清理。
 */
@EnabledIfSystemProperty(named = "qqai.redis.live", matches = "true")
class OfficialReplySequencerRedisTest {

    private static final String GROUP = "live-test-group";
    private static final String MSG = "live-test-msg";
    private static final String KEY = "qqai:official:seq:" + GROUP + ":" + MSG;

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("qqai.redis.test.port", 6379));
        factory.setTimeout(1000L);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        redis.delete(KEY);
    }

    @AfterAll
    static void tearDown() {
        if (redis != null) {
            redis.delete(KEY);
        }
        if (factory != null) {
            factory.destroy();
        }
    }

    @Test
    void luaIncrementsTtlAndLimit() {
        OfficialReplySequencer sequencer = new OfficialReplySequencer(redis, true);

        assertEquals(1, sequencer.next(GROUP, MSG));
        assertEquals(2, sequencer.next(GROUP, MSG));
        assertEquals("2", redis.opsForValue().get(KEY));

        Long ttl = redis.getExpire(KEY);
        assertNotNull(ttl);
        assertTrue(ttl > 3500 && ttl <= 3600, "TTL 应约 3600 秒，实际 " + ttl);

        for (int i = 3; i <= 5; i++) {
            assertEquals(i, sequencer.next(GROUP, MSG));
        }
        BizException ex = assertThrows(BizException.class, () -> sequencer.next(GROUP, MSG));
        assertEquals(429, ex.getCode());
        assertEquals("6", redis.opsForValue().get(KEY), "超限后计数仍保留，与旧实现一致");
    }
}
