package com.ticket.payment.usecase;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.stereotype.Service;

import com.ticket.booking.api.OrderNotConfirmableException;
import com.ticket.payment.exception.PaymentErrorCode;
import com.ticket.payment.exception.PaymentException;
import com.ticket.payment.port.PaymentApproval;
import com.ticket.payment.port.PaymentGateway;
import com.ticket.payment.port.PaymentRejectedException;
import com.ticket.payment.port.PaymentResultUnknownException;
import com.ticket.payment.usecase.PaymentAttemptWriter.StartedPayment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 브라우저 인증을 마친 결제를 승인하고 주문을 확정한다. 단계와 결과별 응답은 {@code docs/core-booking-lifecycle.md}의 "결제 확정", 결정 근거는 ADR 0025다.
 *
 * <p>트랜잭션을 열지 않는다. PG 응답을 기다리는 동안 DB connection을 쥐지 않기 위해서다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfirmPaymentUseCase {
    /** 토스 결제 취소 API의 필수 값(cancelReason)이다. 토스 결제 내역에 취소 사유로 남는다. */
    private static final String LATE_APPROVAL_CANCEL_REASON = "결제 기한 초과";

    private final PaymentAttemptWriter writer;
    private final PaymentGateway paymentGateway;
    private final Clock clock;

    public Output execute(final Input input) {
        final StartedPayment started = writer.start(input, now());
        final PaymentApproval approval = approve(started, input);
        try {
            writer.approve(started, input, approval, now());
        } catch (final OrderNotConfirmableException e) {
            log.warn("payment.late_approval: paymentId={}, reason={}", started.paymentId(), e.getMessage());
            cancelLateApproval(started, input);
            throw new PaymentException(PaymentErrorCode.E9005);
        }
        return new Output(input.orderKey());
    }

    private PaymentApproval approve(final StartedPayment started, final Input input) {
        try {
            return paymentGateway.approve(input.paymentKey(), input.orderKey(), started.amount(), started.attemptKey());
        } catch (final PaymentRejectedException e) {
            writer.fail(started, e.getCode(), e.getMessage(), now());
            throw new PaymentException(PaymentErrorCode.E9004, new Rejection(e.getCode(), e.getMessage()));
        } catch (final PaymentResultUnknownException e) {
            // 시도는 PROCESSING으로 남는다. PG 조회로 정리하는 보정은 #218이 다룬다.
            log.warn("payment.result_unknown: paymentId={}", started.paymentId(), e);
            throw new PaymentException(PaymentErrorCode.E9006);
        }
    }

    /**
     * 기한을 넘겨 승인된 결제를 취소한다. 취소 결과를 모르면 돈이 빠진 채일 수 있어 시도를 PROCESSING으로 남기고 결과 모름으로 응답한다.
     *
     * <p>멱등키는 승인과 같은 시도 키를 쓴다. 토스는 멱등키·API 키·URL·HTTP 메서드 조합으로 중복을 판단하므로 URL이 다른 취소는 승인과 겹치지 않는다
     * (https://docs.tosspayments.com/reference/using-api/authorization).
     */
    private void cancelLateApproval(final StartedPayment started, final Input input) {
        try {
            paymentGateway.cancel(input.paymentKey(), LATE_APPROVAL_CANCEL_REASON, started.attemptKey());
        } catch (final PaymentResultUnknownException e) {
            log.error("payment.late_approval_cancel_failed: paymentId={}", started.paymentId(), e);
            throw new PaymentException(PaymentErrorCode.E9006);
        }
        writer.cancel(started, now());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /**
     * @param paymentKey 브라우저 인증 뒤 토스가 준 결제 번호
     * @param amount 브라우저가 결제창에 넘긴 금액(원). 서버 총액과 비교만 하고 PG에는 서버 총액을 보낸다
     */
    public record Input(String orderKey, String paymentKey, long amount, long memberId) {}

    public record Output(String orderKey) {}

    /** E9004 응답의 {@code error.data}다. PG가 준 거절 코드와 문구를 그대로 담는다. */
    public record Rejection(String pgCode, String pgMessage) {}
}
