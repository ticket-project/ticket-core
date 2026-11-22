package com.ticket.payment.usecase;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.api.OrderPaymentApi;
import com.ticket.booking.api.PayableOrder;
import com.ticket.payment.domain.Payment;
import com.ticket.payment.domain.PaymentRepository;
import com.ticket.payment.domain.PaymentState;
import com.ticket.payment.exception.PaymentErrorCode;
import com.ticket.payment.exception.PaymentException;
import com.ticket.payment.port.PaymentApproval;

import lombok.RequiredArgsConstructor;

/** 결제 확정의 짧은 쓰기 트랜잭션 T1·T2다. 순서는 {@code docs/core-booking-lifecycle.md}의 "결제 확정"을 본다. */
@Service
@RequiredArgsConstructor
public class PaymentAttemptWriter {
    static final String PROVIDER_TOSS = "TOSS";

    private final OrderPaymentApi orderPaymentApi;
    private final PaymentRepository paymentRepository;

    /** T1. 주문을 확인하고 결제 시도를 {@code PROCESSING}으로 저장한다. PG 호출 전에 저장하는 이유는 ADR 0025 결정 3이다. */
    @Transactional
    public StartedPayment start(final ConfirmPaymentUseCase.Input input, final LocalDateTime now) {
        final PayableOrder order = orderPaymentApi
                .findPayableOrder(input.orderKey(), input.memberId(), now)
                .orElseThrow(() -> new PaymentException(PaymentErrorCode.E9000));
        if (!order.payable()) {
            throw new PaymentException(PaymentErrorCode.E9001);
        }
        // 브라우저가 보낸 금액은 바꿔칠 수 있다. 서버 총액과 다르면 PG를 부르지 않는다(승인하지 않은 인증은 돈이 빠지지 않고 만료된다).
        if (order.totalAmount().compareTo(BigDecimal.valueOf(input.amount())) != 0) {
            throw new PaymentException(PaymentErrorCode.E9002);
        }
        final List<Payment> attempts = paymentRepository.findAllByOrderIdOrderByAttemptNoAsc(order.orderId());
        // 결과를 모르는 앞 시도가 있으면 새 시도를 막는다. 앞 시도가 실제로 승인됐다면 이중 결제가 된다.
        if (attempts.stream().anyMatch(attempt -> attempt.getStatus() == PaymentState.PROCESSING)) {
            throw new PaymentException(PaymentErrorCode.E9003);
        }
        final Payment payment = Payment.request(
                order.orderId(),
                // 시도 키는 토스 멱등키로도 쓴다. UUID 36자는 payment_key(64자)와 토스 멱등키 상한(300자) 안에 든다.
                UUID.randomUUID().toString(),
                attempts.size() + 1,
                PROVIDER_TOSS,
                input.paymentKey(),
                order.totalAmount(),
                now);
        payment.process();
        try {
            paymentRepository.save(payment);
        } catch (final DataIntegrityViolationException e) {
            // 같은 토스 결제 번호(uk_payments_provider_payment_key)나 같은 시도 번호(uk_payments_order_attempt)가 동시에 들어왔다.
            throw new PaymentException(PaymentErrorCode.E9003);
        }
        return new StartedPayment(
                payment.getId(), payment.getPaymentKey(), order.totalAmount().longValueExact());
    }

    /** T2. 주문·좌석을 확정하고 시도를 {@code SUCCEEDED}로 바꾼다. 확정할 수 없으면 booking이 던진 예외로 함께 롤백된다. */
    @Transactional
    public void approve(
            final StartedPayment started,
            final ConfirmPaymentUseCase.Input input,
            final PaymentApproval approval,
            final LocalDateTime now) {
        orderPaymentApi.confirmPaidOrder(input.orderKey(), input.memberId(), now);
        load(started).approve(approval.method(), approval.approvedAt());
    }

    @Transactional
    public void fail(final StartedPayment started, final String code, final String message, final LocalDateTime now) {
        load(started).fail(code, message, now);
    }

    @Transactional
    public void cancel(final StartedPayment started, final LocalDateTime now) {
        load(started).cancel(now);
    }

    private Payment load(final StartedPayment started) {
        return paymentRepository
                .findById(started.paymentId())
                .orElseThrow(() -> new IllegalStateException("결제 시도가 없다. paymentId=" + started.paymentId()));
    }

    /**
     * T1이 저장한 시도다.
     *
     * @param attemptKey 우리 결제 시도 키. PG 멱등키로 쓴다.
     * @param amount PG에 보낼 서버 금액(원)
     */
    public record StartedPayment(long paymentId, String attemptKey, long amount) {}
}
