package com.qqai.service;

import com.qqai.config.CreditRiskProperties;
import com.qqai.entity.CreditReservation;
import com.qqai.entity.enums.CreditReservationKind;
import com.qqai.entity.enums.CreditReservationStatus;
import com.qqai.entity.enums.CreditTransactionType;
import com.qqai.exception.BizException;
import com.qqai.exception.CreditErrorCode;
import com.qqai.repository.CreditReservationRepository;
import com.qqai.repository.UserCreditRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 成本风控：区分“计划内赠送”与“收费不足导致的坏账”，并在坏账达到阈值后暂停新的付费 AI 调用。
 *
 * <p>熔断依据来自已提交的 {@code credit_reservation} 结算事实，不依赖进程内计数。因此重启或多实例下
 * 口径一致。模型实际费用只有生成完成后才知道，所以已经放行的并发/长请求仍可能让最终吸收额越过阈值；
 * 熔断保证的是不再继续放行新的付费调用，摘要中的 in-flight 数量与冻结额用于管理员判断剩余敞口。</p>
 */
@Service
public class CreditRiskService {

    private static final Logger log = LoggerFactory.getLogger(CreditRiskService.class);

    public static final String METRIC_SETTLED = "qqai.credit.settled.credits";
    public static final String METRIC_ABSORBED_CREDITS = "qqai.credit.absorbed.credits";
    public static final String METRIC_ABSORBED_EVENTS = "qqai.credit.absorbed.events";
    public static final String METRIC_SPONSORED_CREDITS = "qqai.credit.sponsored.credits";
    public static final String METRIC_CHARGED_CREDITS = "qqai.credit.charged.credits";

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_INCIDENT_RANGE_DAYS = 366;

    private final CreditReservationRepository reservationRepository;
    private final UserCreditRepository userCreditRepository;
    private final CreditRiskProperties properties;
    private final MeterRegistry meterRegistry;

    public CreditRiskService(CreditReservationRepository reservationRepository,
                             UserCreditRepository userCreditRepository,
                             CreditRiskProperties properties,
                             MeterRegistry meterRegistry) {
        this.reservationRepository = reservationRepository;
        this.userCreditRepository = userCreditRepository;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 在付费预授权持有账户行锁之后调用。只读已落账坏账，不开新事务。
     * 达到全站或该用户阈值时抛出 429 + 稳定错误码，调用方会在调用模型前终止。
     */
    public void assertPaidCallAllowed(Long userId) {
        if (userId == null || !properties.isEnabled()) return;
        LocalDateTime since = dayStart(LocalDate.now());
        long globalLimit = properties.getDailyAbsorbedLimit();
        long userLimit = properties.getUserDailyAbsorbedLimit();
        long globalAbsorbed = 0L;
        long userAbsorbed = 0L;
        boolean globalOpen = false;
        boolean userOpen = false;
        if (globalLimit > 0) {
            globalAbsorbed = sumAbsorbed(since);
            globalOpen = globalAbsorbed >= globalLimit;
        }
        if (userLimit > 0) {
            userAbsorbed = sumUserAbsorbed(userId, since);
            userOpen = userAbsorbed >= userLimit;
        }
        if (!globalOpen && !userOpen) return;

        String scope = globalOpen && userOpen ? "GLOBAL_AND_USER" : (globalOpen ? "GLOBAL" : "USER");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scope", scope);
        details.put("absorbedToday", globalAbsorbed);
        details.put("dailyLimit", globalLimit > 0 ? globalLimit : null);
        details.put("userAbsorbedToday", userAbsorbed);
        details.put("userDailyLimit", userLimit > 0 ? userLimit : null);
        details.put("resetsAt", nextDayStart(LocalDate.now()).format(TIME_FORMAT));
        String message = globalOpen
                ? "AI 成本保护已开启：今日全站模型超额吸收费用已达到上限，请明日再试或联系管理员"
                : "AI 成本保护已开启：你今日的模型超额吸收费用已达到个人上限，请明日再试或联系管理员";
        log.warn("AI 成本熔断拦截付费调用: userId={} scope={} globalAbsorbed={}/{} userAbsorbed={}/{}",
                userId, scope, globalAbsorbed, globalLimit, userAbsorbed, userLimit);
        throw new BizException(429, CreditErrorCode.AI_COST_GUARD_OPEN, message, details);
    }

    /**
     * 结算提交后上报指标；事务回滚时不计数。数据库账本是权威口径，指标用于 Prometheus 告警和进程摘要。
     */
    public void recordSettledAfterCommit(CreditReservation reservation) {
        if (reservation == null || reservation.getStatus() != CreditReservationStatus.SETTLED) return;
        // 指标只是旁路观测；即使注册表异常也不能让已经提交的结算对调用方表现为失败。
        Runnable record = () -> {
            try {
                recordMetrics(reservation);
            } catch (RuntimeException e) {
                log.warn("记录信用风险指标失败（账本已提交，不影响结算）: reservationId={} error={}",
                        reservation.getId(), e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    record.run();
                }
            });
        } else {
            record.run();
        }
    }

    private void recordMetrics(CreditReservation reservation) {
        String service = serviceTag(reservation.getTransactionType());
        int actual = nonNegative(reservation.getActualCost());
        int charged = nonNegative(reservation.getChargedAmount());
        Counter.builder(METRIC_SETTLED).tag("service", service).register(meterRegistry).increment(actual);
        if (charged > 0) {
            Counter.builder(METRIC_CHARGED_CREDITS).tag("service", service).register(meterRegistry).increment(charged);
        }
        if (reservation.getKind() == CreditReservationKind.PAID) {
            int absorbed = Math.max(0, actual - charged);
            if (absorbed > 0) {
                Counter.builder(METRIC_ABSORBED_CREDITS).tag("service", service).register(meterRegistry).increment(absorbed);
                Counter.builder(METRIC_ABSORBED_EVENTS).tag("service", service).register(meterRegistry).increment();
                log.warn("AI 模型超额已由平台吸收: reservationId={} userId={} service={} actual={} charged={} absorbed={}",
                        reservation.getId(), reservation.getUserId(), service, actual, charged, absorbed);
            }
        } else {
            Counter.builder(METRIC_SPONSORED_CREDITS).tag("service", service)
                    .tag("kind", reservation.getKind().name()).register(meterRegistry).increment(actual);
        }
    }

    /**
     * 今日风险摘要：数据库落账事实 + 当前在途冻结 + 进程启动以来的指标累计。
     * userId 可为空；提供时额外返回该用户的口径与是否会被拦截。
     */
    public Map<String, Object> summary(Long userId) {
        LocalDate today = LocalDate.now();
        LocalDateTime since = dayStart(today);
        LocalDateTime resetAt = nextDayStart(today);
        long globalAbsorbed = sumAbsorbed(since);
        long globalEvents = reservationRepository.countAbsorbedSince(
                CreditReservationStatus.SETTLED, CreditReservationKind.PAID, since);
        long sponsored = nullSafe(reservationRepository.sumSponsoredSince(
                CreditReservationStatus.SETTLED, CreditReservationKind.PAID, since));
        long billable = nullSafe(reservationRepository.sumBillableCostSince(
                CreditReservationStatus.SETTLED, since));
        long globalLimit = properties.getDailyAbsorbedLimit();
        long userLimit = properties.getUserDailyAbsorbedLimit();
        boolean globalOpen = properties.isEnabled() && globalLimit > 0 && globalAbsorbed >= globalLimit;

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", properties.isEnabled());
        data.put("state", globalOpen ? "OPEN" : "CLOSED");
        data.put("globalOpen", globalOpen);
        data.put("dailyAbsorbedLimit", globalLimit);
        data.put("userDailyAbsorbedLimit", userLimit);
        data.put("absorbedToday", globalAbsorbed);
        data.put("absorbedEventsToday", globalEvents);
        data.put("remainingToday", globalLimit > 0 ? Math.max(0L, globalLimit - globalAbsorbed) : null);
        data.put("sponsoredToday", sponsored);
        data.put("billableCostToday", billable);
        data.put("inflightHolds", reservationRepository.countByStatus(CreditReservationStatus.HOLDING));
        data.put("inflightReserved", nullSafe(reservationRepository.sumReservedByStatus(CreditReservationStatus.HOLDING)));
        data.put("frozenBalances", nullSafe(userCreditRepository.sumFrozenBalances()));
        data.put("dayStart", since.format(TIME_FORMAT));
        data.put("resetsAt", resetAt.format(TIME_FORMAT));
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMAT));
        data.put("process", processMetrics());

        if (userId != null) {
            long userAbsorbed = sumUserAbsorbed(userId, since);
            long userEvents = reservationRepository.countAbsorbedByUserSince(
                    userId, CreditReservationStatus.SETTLED, CreditReservationKind.PAID, since);
            boolean userOpen = properties.isEnabled() && userLimit > 0 && userAbsorbed >= userLimit;
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("userId", userId);
            user.put("absorbedToday", userAbsorbed);
            user.put("absorbedEventsToday", userEvents);
            user.put("userOpen", userOpen);
            user.put("effectiveOpen", globalOpen || userOpen);
            user.put("remainingToday", userLimit > 0 ? Math.max(0L, userLimit - userAbsorbed) : null);
            data.put("user", user);
        }
        return data;
    }

    /** 已发生超额吸收的预授权明细分页；只有真实坏账（PAID 且实际大于实收）进入列表。 */
    public Map<String, Object> incidents(Long userId, LocalDate from, LocalDate to, int page, int size) {
        LocalDate today = LocalDate.now();
        LocalDate startDate = from != null ? from : today.minusDays(6);
        LocalDate endDate = to != null ? to : today;
        if (endDate.isBefore(startDate)) {
            throw new BizException(400, "结束日期不能早于开始日期");
        }
        if (ChronoUnit.DAYS.between(startDate, endDate) > MAX_INCIDENT_RANGE_DAYS) {
            throw new BizException(400, "风险事件查询区间最多 " + (MAX_INCIDENT_RANGE_DAYS + 1) + " 天");
        }
        int pageNumber = Math.max(0, page);
        int pageSize = Math.min(Math.max(size, 1), 100);
        Pageable pageable = PageRequest.of(pageNumber, pageSize, Sort.by(Sort.Direction.DESC, "settledAt"));
        LocalDateTime fromTime = dayStart(startDate);
        LocalDateTime toExclusive = dayStart(endDate.plusDays(1));
        Page<CreditReservation> rows = userId == null
                ? reservationRepository.findRiskIncidents(CreditReservationStatus.SETTLED,
                        CreditReservationKind.PAID, fromTime, toExclusive, pageable)
                : reservationRepository.findRiskIncidentsByUser(userId, CreditReservationStatus.SETTLED,
                        CreditReservationKind.PAID, fromTime, toExclusive, pageable);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", rows.getContent().stream().map(this::incidentView).toList());
        result.put("totalElements", rows.getTotalElements());
        result.put("totalPages", rows.getTotalPages());
        result.put("number", rows.getNumber());
        result.put("size", rows.getSize());
        result.put("from", startDate.toString());
        result.put("to", endDate.toString());
        return result;
    }

    /** 进程启动以来的信用风险指标；重启归零，持久汇总看 summary 的数据库字段。 */
    public Map<String, Object> processMetrics() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settledCredits", counterSum(METRIC_SETTLED));
        out.put("chargedCredits", counterSum(METRIC_CHARGED_CREDITS));
        out.put("absorbedCredits", counterSum(METRIC_ABSORBED_CREDITS));
        out.put("absorbedEvents", counterSum(METRIC_ABSORBED_EVENTS));
        out.put("sponsoredCredits", counterSum(METRIC_SPONSORED_CREDITS));
        return out;
    }

    private Map<String, Object> incidentView(CreditReservation r) {
        int actual = nonNegative(r.getActualCost());
        int charged = nonNegative(r.getChargedAmount());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("reservationId", r.getId());
        row.put("userId", r.getUserId());
        row.put("service", serviceTag(r.getTransactionType()));
        row.put("model", r.getModel());
        row.put("relatedId", r.getRelatedId());
        row.put("reservedAmount", nonNegative(r.getReservedAmount()));
        row.put("actualCost", actual);
        row.put("chargedAmount", charged);
        row.put("absorbedAmount", Math.max(0, actual - charged));
        row.put("remark", r.getResultRemark());
        row.put("settledAt", r.getSettledAt());
        row.put("expiresAt", r.getExpiresAt());
        row.put("requestKey", r.getRequestKey());
        return row;
    }

    private long sumAbsorbed(LocalDateTime since) {
        return nullSafe(reservationRepository.sumAbsorbedSince(
                CreditReservationStatus.SETTLED, CreditReservationKind.PAID, since));
    }

    private long sumUserAbsorbed(Long userId, LocalDateTime since) {
        return nullSafe(reservationRepository.sumAbsorbedByUserSince(
                userId, CreditReservationStatus.SETTLED, CreditReservationKind.PAID, since));
    }

    private double counterSum(String name) {
        double sum = 0;
        for (Counter c : meterRegistry.find(name).counters()) sum += c.count();
        return sum;
    }

    private String serviceTag(CreditTransactionType type) {
        return type == CreditTransactionType.AI_ANALYZE ? "analyze" : "chat";
    }

    private static LocalDateTime dayStart(LocalDate date) {
        return LocalDateTime.of(date, LocalTime.MIN);
    }

    private static LocalDateTime nextDayStart(LocalDate date) {
        return dayStart(date.plusDays(1));
    }

    private static int nonNegative(Integer value) {
        return value != null ? Math.max(0, value) : 0;
    }

    private static long nullSafe(Long value) {
        return value != null ? value : 0L;
    }
}
