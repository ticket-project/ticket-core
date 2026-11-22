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
 * 브라우저 인증을 마친 결제를 승인하고 주문을 확정한다(ADR 0025).
 *
 * <pre>
 * T1 주문 확인·시도 저장 → (트랜잭션 밖) PG 승인 → T2 주문·좌석 확정·시도 성공
 * </pre>
 *
 * <p>이 클래스는 트랜잭션을 열지 않는다. PG 응답을 기다리는 동안 DB connection을 쥐지 않기 위해서다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfirmPaymentUseCase {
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
            // 시도는 PROCESSING으로 남는다. PG 조회로 정리하는 일은 결제 보정 단계(#218)가 맡는다.
            log.warn("payment.result_unknown: paymentId={}", started.paymentId(), e);
            throw new PaymentException(PaymentErrorCode.E9006);
        }
    }

    /** 기한을 넘겨 승인된 결제를 취소한다. 취소 결과를 모르면 돈이 빠진 채일 수 있어 시도를 PROCESSING으로 남기고 결과 모름으로 응답한다. */
    private void cancelLateApproval(final StartedPayment started, final Input input) {
        try {
            paymentGateway.cancel(input.paymentKey(), LATE_APPROVAL_CANCEL_REASON, "cancel-" + started.attemptKey());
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
