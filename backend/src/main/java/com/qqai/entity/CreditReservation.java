package com.qqai.entity;

import com.qqai.entity.enums.CreditReservationKind;
import com.qqai.entity.enums.CreditReservationStatus;
import com.qqai.entity.enums.CreditTransactionType;
import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * 一次 AI 调用的预授权记录。
 *
 * <p>账户的 {@code balance} 始终是用户拥有的总积分，{@code frozenBalance} 是其中为在途请求保留的部分；
 * 真正扣款只在本记录从 HOLDING 进入 SETTLED 时发生。记录行锁保证结算与释放最多只有一个生效，
 * 重复调用结算直接返回已落账结果，重复释放不重复解冻。</p>
 */
@Entity
@Table(name = "credit_reservation", indexes = {
    @Index(name = "idx_credit_reservation_user_status", columnList = "userId,status"),
    @Index(name = "idx_credit_reservation_status_expires", columnList = "status,expiresAt"),
    @Index(name = "idx_credit_reservation_status_settled", columnList = "status,settledAt"),
    @Index(name = "idx_credit_reservation_user_status_settled", columnList = "userId,status,settledAt")
})
public class CreditReservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "request_key", nullable = false, unique = true, length = 100)
    private String requestKey;

    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private CreditTransactionType transactionType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CreditReservationStatus status = CreditReservationStatus.HOLDING;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private CreditReservationKind kind;

    @Column(nullable = false)
    private Integer reservedAmount = 0;

    /** 发起前按规则算出的报价（免费请求不冻结余额，但保留影子成本用于平台成本归因）。 */
    private Integer quotedCost;

    private Integer actualCost;

    private Integer chargedAmount;

    private Integer balanceAfter;

    @Column(length = 128)
    private String model;

    @Column(nullable = false)
    private Integer imageCount = 0;

    @Column(nullable = false)
    private Integer contextMsgCount = 0;

    @Column(length = 500)
    private String resultRemark;

    @Column(length = 100)
    private String relatedId;

    @Column(length = 300)
    private String releaseReason;

    @Column(nullable = false)
    private LocalDateTime expiresAt;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
    private LocalDateTime settledAt;
    private LocalDateTime releasedAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public CreditTransactionType getTransactionType() { return transactionType; }
    public void setTransactionType(CreditTransactionType transactionType) { this.transactionType = transactionType; }
    public CreditReservationStatus getStatus() { return status; }
    public void setStatus(CreditReservationStatus status) { this.status = status; }
    public CreditReservationKind getKind() { return kind; }
    public void setKind(CreditReservationKind kind) { this.kind = kind; }
    public Integer getReservedAmount() { return reservedAmount; }
    public void setReservedAmount(Integer reservedAmount) { this.reservedAmount = reservedAmount; }
    public Integer getQuotedCost() { return quotedCost; }
    public void setQuotedCost(Integer quotedCost) { this.quotedCost = quotedCost; }
    public Integer getActualCost() { return actualCost; }
    public void setActualCost(Integer actualCost) { this.actualCost = actualCost; }
    public Integer getChargedAmount() { return chargedAmount; }
    public void setChargedAmount(Integer chargedAmount) { this.chargedAmount = chargedAmount; }
    public Integer getBalanceAfter() { return balanceAfter; }
    public void setBalanceAfter(Integer balanceAfter) { this.balanceAfter = balanceAfter; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public Integer getImageCount() { return imageCount; }
    public void setImageCount(Integer imageCount) { this.imageCount = imageCount; }
    public Integer getContextMsgCount() { return contextMsgCount; }
    public void setContextMsgCount(Integer contextMsgCount) { this.contextMsgCount = contextMsgCount; }
    public String getResultRemark() { return resultRemark; }
    public void setResultRemark(String resultRemark) { this.resultRemark = resultRemark; }
    public String getRelatedId() { return relatedId; }
    public void setRelatedId(String relatedId) { this.relatedId = relatedId; }
    public String getReleaseReason() { return releaseReason; }
    public void setReleaseReason(String releaseReason) { this.releaseReason = releaseReason; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public LocalDateTime getSettledAt() { return settledAt; }
    public void setSettledAt(LocalDateTime settledAt) { this.settledAt = settledAt; }
    public LocalDateTime getReleasedAt() { return releasedAt; }
    public void setReleasedAt(LocalDateTime releasedAt) { this.releasedAt = releasedAt; }
}
