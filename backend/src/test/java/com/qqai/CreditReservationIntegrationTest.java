package com.qqai;

import com.qqai.entity.CreditReservation;
import com.qqai.entity.CreditTransaction;
import com.qqai.entity.User;
import com.qqai.entity.UserCredit;
import com.qqai.config.CreditRiskProperties;
import com.qqai.entity.enums.CreditReservationStatus;
import com.qqai.entity.enums.CreditTransactionType;
import com.qqai.exception.BizException;
import com.qqai.exception.CreditErrorCode;
import com.qqai.repository.CreditReservationRepository;
import com.qqai.repository.CreditTransactionRepository;
import com.qqai.repository.UserCreditRepository;
import com.qqai.repository.UserRepository;
import com.qqai.service.CreditRuleService;
import com.qqai.service.CreditRiskService;
import com.qqai.service.CreditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 计费与回复一致性：模型调用前预授权、成功后才结算、失败只解冻；并发下不超卖、不重复扣费、不透支。
 */
@SpringBootTest(properties = {
        "credits.reservation.reap-initial-delay-ms=3600000",
        "credits.reservation.reap-interval-ms=3600000"
})
class CreditReservationIntegrationTest {

    @Autowired private CreditService creditService;
    @Autowired private CreditRiskService creditRiskService;
    @Autowired private CreditRiskProperties creditRiskProperties;
    @Autowired private CreditRuleService creditRuleService;
    @Autowired private UserRepository userRepository;
    @Autowired private UserCreditRepository userCreditRepository;
    @Autowired private CreditTransactionRepository creditTransactionRepository;
    @Autowired private CreditReservationRepository creditReservationRepository;

    private Long userId;

    @BeforeEach
    void setUp() {
        creditReservationRepository.deleteAll();
        creditTransactionRepository.deleteAll();
        userCreditRepository.deleteAll();
        userRepository.deleteAll();

        User user = new User();
        user.setUsername("credit-hold-user");
        user.setPassword("x");
        user.setRole("USER");
        user.setActive(true);
        user.setTokenVersion(0);
        user.setCreatedAt(LocalDateTime.now());
        userId = userRepository.save(user).getId();
        creditService.ensureAccount(userId);
    }

    private List<Object> runConcurrently(int threads, Callable<Object> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    return task.call();
                } catch (Exception e) {
                    return e;
                }
            }));
        }
        start.countDown();
        List<Object> results = new ArrayList<>();
        for (Future<Object> f : futures) results.add(f.get(60, TimeUnit.SECONDS));
        pool.shutdownNow();
        return results;
    }

    private UserCredit account() {
        return userCreditRepository.findByUserId(userId).orElseThrow();
    }

    private List<CreditTransaction> typedTransactions(CreditTransactionType type) {
        return creditTransactionRepository.findAll().stream().filter(tx -> tx.getType() == type).toList();
    }

    private Long createUser(String username) {
        User user = new User();
        user.setUsername(username);
        user.setPassword("x");
        user.setRole("USER");
        user.setActive(true);
        user.setTokenVersion(0);
        user.setCreatedAt(LocalDateTime.now());
        return userRepository.save(user).getId();
    }

    @Test
    @DisplayName("聊天：预授权只冻结不改总余额；并发重复结算只扣一次且全额退回多余冻结")
    void chatReservationSettlesOnceAndReleasesUnusedHold() throws Exception {
        UserCredit before = account();
        int initialBalance = before.getBalance();
        assertTrue(initialBalance >= 2, "测试前提：新用户默认积分足够");

        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 2, "conv-reserve-1", false);
        assertNotNull(hold.getId());
        assertEquals(CreditReservationStatus.HOLDING, hold.getStatus());
        int reserved = hold.getReservedAmount();
        assertTrue(reserved > 0);
        assertEquals(initialBalance, account().getBalance(), "冻结期间用户总余额不变");
        assertEquals(reserved, account().getFrozenBalance(), "冻结额计入 frozenBalance");

        // 同一个预授权被重复/并发结算：行锁保证只有第一个真正落账，其余返回已落账结果。
        List<Object> results = runConcurrently(4, () -> creditService.settleChatReservation(
                hold.getId(), userId, 1000, 500));
        assertTrue(results.stream().noneMatch(Exception.class::isInstance), "重复结算应幂等返回而非报错: " + results);
        CreditService.CreditCostResult first = (CreditService.CreditCostResult) results.get(0);
        assertTrue(first.getCost() > 0 && first.getCost() <= reserved, "本次真实费用应由预授权覆盖");
        for (Object result : results) {
            CreditService.CreditCostResult cost = (CreditService.CreditCostResult) result;
            assertEquals(first.getCost(), cost.getCost());
            assertEquals(first.getBalanceAfter(), cost.getBalanceAfter());
        }

        UserCredit after = account();
        assertEquals(initialBalance - first.getCost(), after.getBalance(), "只扣实际费用，未用冻结自动释放");
        assertEquals(0, after.getFrozenBalance());
        assertEquals(first.getCost(), after.getTotalSpent());
        List<CreditTransaction> chats = typedTransactions(CreditTransactionType.AI_CHAT);
        assertEquals(1, chats.size(), "并发重复结算只生成一条扣费流水");
        assertEquals(first.getCost(), chats.get(0).getAmount());
        assertEquals("conv-reserve-1", chats.get(0).getRelatedId());

        CreditReservation settled = creditReservationRepository.findById(hold.getId()).orElseThrow();
        assertEquals(CreditReservationStatus.SETTLED, settled.getStatus());
        assertEquals(first.getCost(), settled.getActualCost());
        assertEquals(first.getCost(), settled.getChargedAmount());

        // 已结算后再尝试释放不能回滚，也不能改变第二次结算的返回值。
        creditService.releaseReservation(hold.getId(), userId, "迟到的异常回调");
        assertEquals(after.getBalance(), account().getBalance());
        assertEquals(CreditReservationStatus.SETTLED,
                creditReservationRepository.findById(hold.getId()).orElseThrow().getStatus());
        CreditService.CreditCostResult replay = creditService.settleChatReservation(
                hold.getId(), userId, 999999, 999999);
        assertEquals(first.getCost(), replay.getCost(), "重试不能按新参数再次收费");
        assertEquals(1, typedTransactions(CreditTransactionType.AI_CHAT).size());
    }

    @Test
    @DisplayName("失败释放：全额解冻、不产生消费流水，重复释放幂等；已释放后拒绝结算")
    void releaseOnModelFailureIsIdempotentAndUnchargeable() {
        int initialBalance = account().getBalance();
        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 1, 0, "conv-failure", false);
        int reserved = hold.getReservedAmount();
        assertTrue(reserved > 0);
        assertEquals(reserved, account().getFrozenBalance());

        creditService.releaseReservation(hold.getId(), userId, "模型调用超时");
        creditService.releaseReservation(hold.getId(), userId, "模型调用超时");
        UserCredit released = account();
        assertEquals(initialBalance, released.getBalance(), "失败不收钱");
        assertEquals(0, released.getFrozenBalance(), "重复释放不能多解冻");
        assertEquals(0, released.getTotalSpent());
        assertEquals(0, typedTransactions(CreditTransactionType.AI_CHAT).size());
        CreditReservation row = creditReservationRepository.findById(hold.getId()).orElseThrow();
        assertEquals(CreditReservationStatus.RELEASED, row.getStatus());
        assertNull(row.getActualCost());
        assertNotNull(row.getReleasedAt());

        BizException rejected = assertThrows(BizException.class,
                () -> creditService.settleChatReservation(hold.getId(), userId, 100, 100));
        assertEquals(409, rejected.getCode());
        assertEquals(initialBalance, account().getBalance(), "已释放的授权不可被迟到响应重新扣费");
    }

    @Test
    @DisplayName("并发预授权：在途冻结不被其它请求重复使用，结算总额不超用户实际拥有的积分")
    void concurrentReservationsDoNotOversell() throws Exception {
        int initialBalance = account().getBalance();
        List<Object> reservedResults = runConcurrently(10, () -> creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-concurrent", false));
        List<CreditReservation> holds = new ArrayList<>();
        for (Object result : reservedResults) {
            if (result instanceof CreditReservation r) holds.add(r);
            else {
                assertTrue(result instanceof BizException, "未拿到冻结额时只能业务拒绝，实际=" + result);
                assertEquals("INSUFFICIENT_CREDITS", ((BizException) result).getErrorCode());
            }
        }
        assertFalse(holds.isEmpty());
        assertTrue(holds.size() < 10, "余额有限时并发预授权必须有拒绝，不能人人放行");
        int frozenSum = holds.stream().mapToInt(CreditReservation::getReservedAmount).sum();
        assertEquals(initialBalance, frozenSum, "所有可用额被串行分配，任何一笔冻结都不能被第二笔重复占用");
        assertEquals(initialBalance, account().getBalance());
        assertEquals(initialBalance, account().getFrozenBalance());
    }

    @Test
    @DisplayName("并发结算多笔预授权：每笔仅扣一次，最终余额=初始-各笔实扣之和且无剩余冻结")
    void concurrentSettlementsOfDistinctHoldsStayWithinBalance() throws Exception {
        int initialBalance = account().getBalance();
        List<CreditReservation> holds = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            holds.add(creditService.reserveForChat(userId, "reservation-test-model", 0, 0, "conv-multi", false));
        }
        assertTrue(holds.stream().mapToInt(CreditReservation::getReservedAmount).sum() <= initialBalance);
        int frozen = account().getFrozenBalance();
        assertEquals(holds.stream().mapToInt(CreditReservation::getReservedAmount).sum(), frozen);

        ExecutorService pool = Executors.newFixedThreadPool(holds.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (CreditReservation hold : holds) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    return creditService.settleChatReservation(hold.getId(), userId, 1000, 500);
                } catch (Exception e) {
                    return e;
                }
            }));
        }
        start.countDown();
        int chargedSum = 0;
        for (Future<Object> future : futures) {
            Object result = future.get(60, TimeUnit.SECONDS);
            assertTrue(result instanceof CreditService.CreditCostResult, "并发结算不应异常: " + result);
            CreditService.CreditCostResult cost = (CreditService.CreditCostResult) result;
            assertTrue(cost.getCost() > 0);
            chargedSum += cost.getCost();
        }
        pool.shutdownNow();

        UserCredit after = account();
        assertTrue(chargedSum <= initialBalance, "总扣款不能超过用户已有余额");
        assertEquals(initialBalance - chargedSum, after.getBalance());
        assertEquals(0, after.getFrozenBalance(), "所有已结算预授权均已解除");
        assertEquals(chargedSum, after.getTotalSpent());
        assertEquals(holds.size(), typedTransactions(CreditTransactionType.AI_CHAT).size());
    }

    @Test
    @DisplayName("超额保护：实际费用大于余额时只扣可用额，绝不扣成负数或产生欠款")
    void actualCostAboveBalanceIsCappedAtCollectableAmount() {
        Map<String, Object> metricBefore = creditRiskService.processMetrics();
        UserCredit account = account();
        int originalBalance = account.getBalance();
        account.setBalance(1);
        userCreditRepository.saveAndFlush(account);

        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-overage", false);
        assertEquals(1, hold.getReservedAmount(), "只有 1 分可用时只授权这 1 分");
        assertEquals(1, account().getFrozenBalance());

        CreditService.CreditCostResult result = creditService.settleChatReservation(
                hold.getId(), userId, 100000, 100000);
        assertEquals(1, result.getCost(), "只能收取已冻结的 1 分");
        assertEquals(0, result.getBalanceAfter());
        UserCredit after = account();
        assertEquals(0, after.getBalance());
        assertEquals(0, after.getFrozenBalance());
        assertEquals(1, after.getTotalSpent());
        CreditReservation settled = creditReservationRepository.findById(hold.getId()).orElseThrow();
        assertTrue(settled.getActualCost() > 1, "超大用量按真实费率计算高于余额");
        assertEquals(1, settled.getChargedAmount());
        assertTrue(settled.getResultRemark().contains("/WAIVED:"), "账面明确标注平台吸收的超额");
        assertEquals(1, typedTransactions(CreditTransactionType.AI_CHAT).get(0).getAmount());

        long absorbed = settled.getActualCost() - settled.getChargedAmount();
        Map<String, Object> summary = creditRiskService.summary(userId);
        assertEquals(absorbed, ((Number) summary.get("absorbedToday")).longValue());
        assertEquals(1L, ((Number) summary.get("absorbedEventsToday")).longValue());
        assertEquals(0L, ((Number) summary.get("sponsoredToday")).longValue(), "坏账不能混入计划内赠送");
        assertEquals(settled.getActualCost().longValue(), ((Number) summary.get("billableCostToday")).longValue());
        assertFalse((Boolean) summary.get("globalOpen"), "夹具只越个人限额，不应误报全站熔断");
        @SuppressWarnings("unchecked")
        Map<String, Object> userRisk = (Map<String, Object>) summary.get("user");
        assertEquals(absorbed, ((Number) userRisk.get("absorbedToday")).longValue());
        assertEquals(Boolean.TRUE, userRisk.get("userOpen"));
        assertEquals(Boolean.TRUE, userRisk.get("effectiveOpen"));
        Map<String, Object> incidents = creditRiskService.incidents(userId, LocalDate.now(), LocalDate.now(), 0, 20);
        assertEquals(1L, ((Number) incidents.get("totalElements")).longValue());
        @SuppressWarnings("unchecked")
        Map<String, Object> incident = ((List<Map<String, Object>>) incidents.get("content")).get(0);
        assertEquals(hold.getId(), ((Number) incident.get("reservationId")).longValue());
        assertEquals(absorbed, ((Number) incident.get("absorbedAmount")).longValue());
        assertEquals(settled.getActualCost().longValue(), ((Number) incident.get("actualCost")).longValue());
        assertEquals(1, ((Number) incident.get("chargedAmount")).longValue());
        assertEquals("chat", incident.get("service"));
        Map<String, Object> metricAfter = creditRiskService.processMetrics();
        assertEquals(1.0, ((Number) metricAfter.get("absorbedEvents")).doubleValue()
                - ((Number) metricBefore.get("absorbedEvents")).doubleValue(), 0.0001);
        assertEquals((double) absorbed, ((Number) metricAfter.get("absorbedCredits")).doubleValue()
                - ((Number) metricBefore.get("absorbedCredits")).doubleValue(), 0.0001);

        creditService.grantPoints(userId, originalBalance, CreditTransactionType.ADMIN_GRANT, "测试恢复", null, null);
        boolean originalEnabled = creditRiskProperties.isEnabled();
        try {
            BizException blocked = assertThrows(BizException.class, () -> creditService.reserveForChat(
                    userId, "reservation-test-model", 0, 0, "conv-after-breaker", false));
            assertEquals(429, blocked.getCode());
            assertEquals(CreditErrorCode.AI_COST_GUARD_OPEN, blocked.getErrorCode());
            @SuppressWarnings("unchecked")
            Map<String, Object> details = (Map<String, Object>) blocked.getDetails();
            assertEquals("USER", details.get("scope"));
            assertEquals(0, account().getFrozenBalance(), "熔断在增加冻结前拒绝");

            creditRiskProperties.setEnabled(false);
            CreditReservation next = creditService.reserveForChat(
                    userId, "reservation-test-model", 0, 0, "conv-after-breaker", false);
            creditService.releaseReservation(next.getId(), userId, "测试结束");
        } finally {
            creditRiskProperties.setEnabled(originalEnabled);
        }
    }

    @Test
    @DisplayName("全站熔断：任一用户坏账触线后拦截其他用户的付费调用，管理员免费仍可通行")
    void globalRiskGuardBlocksNewPaidCallsAcrossUsers() {
        boolean oldEnabled = creditRiskProperties.isEnabled();
        long oldDaily = creditRiskProperties.getDailyAbsorbedLimit();
        long oldUser = creditRiskProperties.getUserDailyAbsorbedLimit();
        try {
            creditRiskProperties.setEnabled(true);
            creditRiskProperties.setDailyAbsorbedLimit(100);
            creditRiskProperties.setUserDailyAbsorbedLimit(0);
            UserCredit account = account();
            account.setBalance(1);
            userCreditRepository.saveAndFlush(account);
            CreditReservation hold = creditService.reserveForChat(
                    userId, "risk-global-model", 0, 0, "conv-global-loss", false);
            CreditService.CreditCostResult settled = creditService.settleChatReservation(
                    hold.getId(), userId, 100000, 100000);
            assertTrue(settled.getCost() < 100, "夹具只收 1 分，其余形成吸收坏账");
            assertTrue(creditRiskService.summary(userId).get("globalOpen").equals(true));

            Long peerId = createUser("risk-global-peer");
            creditService.ensureAccount(peerId);
            BizException blocked = assertThrows(BizException.class, () -> creditService.reserveForChat(
                    peerId, "risk-global-model", 0, 0, "conv-peer", false));
            assertEquals(429, blocked.getCode());
            assertEquals("GLOBAL", ((Map<?, ?>) blocked.getDetails()).get("scope"));

            CreditReservation adminFree = creditService.reserveForChat(
                    peerId, "risk-global-model", 0, 0, "conv-peer-free", true);
            assertEquals(0, adminFree.getReservedAmount(), "赠送规则不在坏账熔断范围");
            creditService.releaseReservation(adminFree.getId(), peerId, "测试释放");
        } finally {
            creditRiskProperties.setEnabled(oldEnabled);
            creditRiskProperties.setDailyAbsorbedLimit(oldDaily);
            creditRiskProperties.setUserDailyAbsorbedLimit(oldUser);
        }
    }

    @Test
    @DisplayName("真实费用高于预授权但低于总余额：差额从其它可用余额补收，不把未冻结的钱当成免费")
    void actualCostAboveHoldIsCollectedFromRemainingAvailableBalance() {
        UserCredit account = account();
        int originalBalance = account.getBalance();
        account.setBalance(500);
        userCreditRepository.saveAndFlush(account);

        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-extra-collect", false);
        assertTrue(hold.getReservedAmount() < 150, "预授权只是预估倍数，不等同于最终费用");
        CreditService.CreditCostResult result = creditService.settleChatReservation(
                hold.getId(), userId, 10000, 10000);
        int actual = result.getCost();
        assertTrue(actual > hold.getReservedAmount() && actual < 500, "夹具应命中：冻结额 < 实际费用 < 总余额");
        assertEquals(500 - actual, result.getBalanceAfter());
        UserCredit after = account();
        assertEquals(500 - actual, after.getBalance());
        assertEquals(0, after.getFrozenBalance());
        assertEquals(actual, after.getTotalSpent());
        CreditReservation settled = creditReservationRepository.findById(hold.getId()).orElseThrow();
        assertEquals(actual, settled.getActualCost());
        assertEquals(actual, settled.getChargedAmount());
        assertFalse(settled.getResultRemark().contains("/WAIVED:"), "足额收取时不应误标平台豁免");
        creditService.grantPoints(userId, originalBalance, CreditTransactionType.ADMIN_GRANT, "测试恢复", null, null);
    }

    @Test
    @DisplayName("月度免费额度：在途免费请求也占配额，并发/连续提交不能把同一免费名额用两次")
    void activeQuotaFreeReservationConsumesMonthlyQuotaSlot() {
        int originalQuota = creditRuleService.getRule().getMonthlyFreeQuota() != null
                ? creditRuleService.getRule().getMonthlyFreeQuota() : 0;
        var rule = creditRuleService.getRule();
        rule.setMonthlyFreeQuota(1);
        creditRuleService.setRule(rule);
        try {
            CreditReservation first = creditService.reserveForChat(
                    userId, "reservation-test-model", 0, 0, "conv-quota-1", false);
            assertEquals(0, first.getReservedAmount());
            assertEquals(com.qqai.entity.enums.CreditReservationKind.QUOTA_FREE, first.getKind());
            CreditReservation second = creditService.reserveForChat(
                    userId, "reservation-test-model", 0, 0, "conv-quota-2", false);
            assertTrue(second.getReservedAmount() > 0, "免费名额已被在途请求占用，第二笔应真实冻结余额");
            assertEquals(com.qqai.entity.enums.CreditReservationKind.PAID, second.getKind());
            creditService.releaseReservation(second.getId(), userId, "测试第二笔失败释放");

            CreditService.CreditCostResult free = creditService.settleChatReservation(first.getId(), userId, 1000, 500);
            assertEquals(0, free.getCost());
            assertTrue(free.isQuotaFree());
            CreditReservation third = creditService.reserveForChat(
                    userId, "reservation-test-model", 0, 0, "conv-quota-3", false);
            assertEquals(com.qqai.entity.enums.CreditReservationKind.PAID, third.getKind(),
                    "免费请求结算后流水占满月配额，后续请求应付费");
            creditService.releaseReservation(third.getId(), userId, "测试第三笔释放");
        } finally {
            rule = creditRuleService.getRule();
            rule.setMonthlyFreeQuota(originalQuota);
            creditRuleService.setRule(rule);
        }
    }

    @Test
    @DisplayName("预授权保护其它扣费：可用额不能被管理员调减/其它消费突破，结算仍能使用本笔冻结")
    void otherSpendsCannotConsumeFrozenFunds() {
        int initialBalance = account().getBalance();
        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-protected", false);
        int reserved = hold.getReservedAmount();
        int available = initialBalance - reserved;
        assertTrue(available > 0);

        assertThrows(BizException.class, () -> creditService.spendPoints(
                userId, available + 1, CreditTransactionType.ADMIN_DEDUCT, "不应允许", "test"));
        assertThrows(BizException.class, () -> creditService.adminAdjust(userId, -(available + 1), "不应允许", 1L));
        creditService.spendPoints(userId, available, CreditTransactionType.ADMIN_DEDUCT, "合法扣掉可用额", "test");
        UserCredit constrained = account();
        assertEquals(reserved, constrained.getBalance());
        assertEquals(reserved, constrained.getFrozenBalance());

        CreditService.CreditCostResult settled = creditService.settleChatReservation(
                hold.getId(), userId, 1000, 500);
        assertTrue(settled.getCost() > 0 && settled.getCost() <= reserved);
        assertEquals(reserved - settled.getCost(), account().getBalance());
        assertEquals(0, account().getFrozenBalance());
    }

    @Test
    @DisplayName("分析：按确定报价整笔冻结；结算/重放/释放不重复扣费")
    void analyzeReservationIsExactAndIdempotent() {
        int initialBalance = account().getBalance();
        CreditReservation hold = creditService.reserveForAnalyze(
                userId, 5, "summary", "group-reserve-1", false);
        int quote = hold.getReservedAmount();
        assertTrue(quote > 0);
        assertEquals(initialBalance, account().getBalance());
        assertEquals(quote, account().getFrozenBalance());

        CreditService.CreditCostResult settled = creditService.settleAnalyzeReservation(hold.getId(), userId);
        assertEquals(quote, settled.getCost());
        assertEquals(initialBalance - quote, settled.getBalanceAfter());
        assertEquals(0, account().getFrozenBalance());
        assertEquals(1, typedTransactions(CreditTransactionType.AI_ANALYZE).size());
        assertEquals("group-reserve-1", typedTransactions(CreditTransactionType.AI_ANALYZE).get(0).getRelatedId());

        CreditService.CreditCostResult replay = creditService.settleAnalyzeReservation(hold.getId(), userId);
        assertEquals(settled.getCost(), replay.getCost());
        assertEquals(settled.getBalanceAfter(), replay.getBalanceAfter());
        assertEquals(1, typedTransactions(CreditTransactionType.AI_ANALYZE).size());
        creditService.releaseReservation(hold.getId(), userId, "迟到释放");
        assertEquals(initialBalance - quote, account().getBalance(), "已结算分析不可被释放退回");
        assertEquals(CreditReservationStatus.SETTLED,
                creditReservationRepository.findById(hold.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("免费与过期：管理员免费不冻结不扣款；崩溃遗留冻结过期后自动解除")
    void freeAdminAndExpiredHoldsAreHandled() {
        int initialBalance = account().getBalance();
        CreditReservation adminHold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-admin-free", true);
        assertEquals(0, adminHold.getReservedAmount());
        assertEquals(0, account().getFrozenBalance());
        CreditService.CreditCostResult adminSettled = creditService.settleChatReservation(adminHold.getId(), userId, 1000, 1000);
        assertTrue(adminSettled.isAdminFree());
        assertEquals(0, adminSettled.getCost());
        assertEquals(initialBalance, account().getBalance());
        CreditService.CreditCostResult adminReplay = creditService.settleChatReservation(adminHold.getId(), userId, 1, 1);
        assertEquals(0, adminReplay.getCost());
        assertEquals(1, typedTransactions(CreditTransactionType.AI_CHAT).stream().filter(tx -> tx.getAmount() == 0).count());
        CreditReservation adminSettledRow = creditReservationRepository.findById(adminHold.getId()).orElseThrow();
        assertTrue(adminSettledRow.getActualCost() > 0, "管理员免费仍有计费口径影子成本");
        assertEquals(0, adminSettledRow.getChargedAmount());
        Map<String, Object> freeRisk = creditRiskService.summary(userId);
        assertEquals(adminSettledRow.getActualCost().longValue(), ((Number) freeRisk.get("sponsoredToday")).longValue());
        assertEquals(0L, ((Number) freeRisk.get("absorbedToday")).longValue(), "主动赠送不是超额坏账");
        assertEquals(0L, ((Number) creditRiskService.incidents(userId, null, null, 0, 20)
                .get("totalElements")).longValue());

        CreditReservation stale = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-stale", false);
        int staleReserved = stale.getReservedAmount();
        assertTrue(staleReserved > 0);
        stale.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        creditReservationRepository.saveAndFlush(stale);
        assertTrue(creditService.releaseExpiredReservations() >= 1, "应回收刚过期的冻结");
        assertEquals(0, account().getFrozenBalance());
        assertEquals(initialBalance, account().getBalance());
        CreditReservation released = creditReservationRepository.findById(stale.getId()).orElseThrow();
        assertEquals(CreditReservationStatus.RELEASED, released.getStatus());
        assertTrue(released.getReleaseReason().contains("过期"));
        assertThrows(BizException.class, () -> creditService.settleChatReservation(stale.getId(), userId, 1, 1));
    }

    @Test
    @DisplayName("越权保护：其他用户不能借预授权 id 结算或释放")
    void reservationCannotBeSettledByAnotherUser() {
        CreditReservation hold = creditService.reserveForChat(
                userId, "reservation-test-model", 0, 0, "conv-owner", false);
        BizException denied = assertThrows(BizException.class,
                () -> creditService.settleChatReservation(hold.getId(), userId + 9999L, 1, 1));
        assertEquals(403, denied.getCode());
        assertEquals(hold.getReservedAmount(), account().getFrozenBalance(), "越权失败不得改变冻结");
    }
}
