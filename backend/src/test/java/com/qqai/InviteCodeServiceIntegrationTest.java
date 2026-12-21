package com.qqai;

import com.qqai.entity.InviteCode;
import com.qqai.exception.BizException;
import com.qqai.repository.InviteCodeRepository;
import com.qqai.service.InviteCodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class InviteCodeServiceIntegrationTest {

    @Autowired
    private InviteCodeService service;

    @Autowired
    private InviteCodeRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void createThenConsumeUpToMaxUses() {
        InviteCode code = service.create("admin", 2, null, "测试");

        service.consume(code.getCode().toLowerCase());
        service.consume(code.getCode());

        InviteCode reloaded = repository.findById(code.getId()).orElseThrow();
        assertEquals(2, reloaded.getUsedCount());
        assertThrows(BizException.class, () -> service.consume(code.getCode()), "用尽后应拒绝");
    }

    @Test
    void unknownOrBlankCodeIsRejected() {
        assertThrows(BizException.class, () -> service.consume("NOPE1234"));
        assertThrows(BizException.class, () -> service.consume(" "));
    }

    @Test
    void expiredCodeIsRejected() {
        InviteCode invite = new InviteCode();
        invite.setCode("EXPIRED1");
        invite.setMaxUses(1);
        invite.setUsedCount(0);
        invite.setActive(true);
        invite.setCreatedAt(LocalDateTime.now().minusDays(2));
        invite.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        repository.save(invite);

        assertThrows(BizException.class, () -> service.consume("EXPIRED1"));
        assertEquals(0, repository.findById(invite.getId()).orElseThrow().getUsedCount());
    }

    @Test
    void revokedCodeIsRejected() {
        InviteCode invite = service.create("admin", 1, null, null);
        service.revoke(invite.getId());

        assertThrows(BizException.class, () -> service.consume(invite.getCode()));
    }

    @Test
    void concurrentConsumeDoesNotExceedMaxUses() throws Exception {
        InviteCode invite = service.create("admin", 3, null, "并发");
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        service.consume(invite.getCode());
                        success.incrementAndGet();
                    } catch (BizException e) {
                        rejected.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "并发消费超时");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(3, success.get(), "只能成功消费 maxUses 次");
        assertEquals(threads - 3, rejected.get());
        assertEquals(3, repository.findById(invite.getId()).orElseThrow().getUsedCount());
    }

    @Test
    void listReturnsNewestFirstAndValidationRejectsBadCreate() {
        InviteCode first = service.create("admin", 1, null, "first");
        InviteCode second = service.create("admin", 1, null, "second");
        assertNotEquals(first.getCode(), second.getCode());

        LocalDateTime sameInstant = LocalDateTime.of(2026, 12, 21, 12, 0);
        first.setCreatedAt(sameInstant);
        second.setCreatedAt(sameInstant);
        repository.saveAndFlush(first);
        repository.saveAndFlush(second);

        List<InviteCode> all = service.list();
        assertEquals(2, all.size());
        assertEquals(second.getId(), all.get(0).getId(), "创建时间相同时应按较新的 ID 稳定排在前面");

        assertThrows(BizException.class, () -> service.create("admin", 0, null, null));
        assertThrows(BizException.class, () -> service.create("admin", 1, LocalDateTime.now().minusMinutes(1), null));
    }
}
