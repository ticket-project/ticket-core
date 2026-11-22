package com.ticket.payment.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.jspecify.annotations.Nullable;

import com.ticket.shared.jpa.AuditedEntity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Order에 대한 한 번의 결제 시도다(docs/glossary.md의 Payment, ADR 0005).
 *
 * <p>Order 하나에는 여러 Payment가 있을 수 있고(`1:0..N`), Payment 한 건이 실패해도 Order는 만료 전까지 다시 결제를 시도할 수 있다. {@code orderId}는
 * booking {@code Order}에 대한 scalar 참조일 뿐 JPA 연관관계가 아니다 — cross-module JPA 관계와 물리 FK는 만들지 않는다(ADR 0003 §4).
 *
 * <p>결제 확정 흐름(ADR 0025)은 PG를 부르기 전에 시도를 {@code PROCESSING}으로 저장하고, 승인되면 {@code SUCCEEDED}, 거절되면 {@code FAILED}, 기한을 넘겨
 * 승인돼 취소하면 {@code CANCELED}로 바꾼다. 결과를 모르면 {@code PROCESSING}으로 남는다.
 */
@Getter
@Entity
@Table(name = "PAYMENTS")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Payment extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "payment_key", nullable = false, length = 64)
    private String paymentKey;

    @Column(name = "attempt_no", nullable = false)
    private Integer attemptNo;

    @Column(nullable = false, length = 32)
    private String provider;

    /** 토스 승인 응답의 결제 수단("카드", "간편결제" 등)이다. 승인 전에는 모른다. */
    @Column(length = 32)
    private @Nullable String method;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentState status;

    /** PG가 만든 결제 번호(토스 paymentKey)다. 유일 제약이 같은 결제의 중복 확정 요청을 막는다. */
    @Column(name = "provider_payment_key", length = 200)
    private @Nullable String providerPaymentKey;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "approved_at")
    private @Nullable LocalDateTime approvedAt;

    @Column(name = "failed_at")
    private @Nullable LocalDateTime failedAt;

    @Column(name = "canceled_at")
    private @Nullable LocalDateTime canceledAt;

    @Column(name = "failure_code", length = 64)
    private @Nullable String failureCode;

    @Column(name = "failure_message", length = 1000)
    private @Nullable String failureMessage;

    private Payment(
            final Long orderId,
            final String paymentKey,
            final Integer attemptNo,
            final String provider,
            final String providerPaymentKey,
            final BigDecimal amount,
            final LocalDateTime requestedAt) {
        this.orderId = orderId;
        this.paymentKey = paymentKey;
        this.attemptNo = attemptNo;
        this.provider = provider;
        this.providerPaymentKey = providerPaymentKey;
        this.amount = amount;
        this.status = PaymentState.READY;
        this.requestedAt = requestedAt;
    }

    /** 결제 시도를 만든다. {@code paymentKey}는 우리가 만든 시도 키(PG 멱등키로도 쓴다), {@code providerPaymentKey}는 브라우저 인증 뒤 PG가 준 결제 번호다. */
    public static Payment request(
            final Long orderId,
            final String paymentKey,
            final Integer attemptNo,
            final String provider,
            final String providerPaymentKey,
            final BigDecimal amount,
            final LocalDateTime requestedAt) {
        return new Payment(orderId, paymentKey, attemptNo, provider, providerPaymentKey, amount, requestedAt);
    }

    public void process() {
        if (status != PaymentState.READY) {
            throw new IllegalStateException("READY 상태의 Payment만 process 할 수 있습니다. currentStatus=" + status);
        }
        this.status = PaymentState.PROCESSING;
    }

    public void approve(final @Nullable String method, final LocalDateTime approvedAt) {
        validateRetryableTransition("approve");
        this.status = PaymentState.SUCCEEDED;
        this.method = method;
        this.approvedAt = approvedAt;
    }

    public void fail(final String failureCode, final String failureMessage, final LocalDateTime failedAt) {
        validateRetryableTransition("fail");
        this.status = PaymentState.FAILED;
        this.failureCode = failureCode;
        this.failureMessage = failureMessage;
        this.failedAt = failedAt;
    }

    public void cancel(final LocalDateTime canceledAt) {
        validateRetryableTransition("cancel");
        this.status = PaymentState.CANCELED;
        this.canceledAt = canceledAt;
    }

    public boolean isTerminal() {
        return status == PaymentState.SUCCEEDED || status == PaymentState.FAILED || status == PaymentState.CANCELED;
    }

    private void validateRetryableTransition(final String action) {
        if (status != PaymentState.READY && status != PaymentState.PROCESSING) {
            throw new IllegalStateException(
                    "READY/PROCESSING 상태의 Payment만 " + action + " 할 수 있습니다. currentStatus=" + status);
        }
    }
}
