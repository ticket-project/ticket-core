package com.ticket.payment.toss;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Set;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import com.ticket.payment.port.PaymentApproval;
import com.ticket.payment.port.PaymentGateway;
import com.ticket.payment.port.PaymentRejectedException;
import com.ticket.payment.port.PaymentResultUnknownException;
import com.ticket.payment.toss.TossPaymentsApi.CancelRequest;
import com.ticket.payment.toss.TossPaymentsApi.ConfirmRequest;
import com.ticket.payment.toss.TossPaymentsApi.TossError;
import com.ticket.payment.toss.TossPaymentsApi.TossPayment;

import lombok.extern.slf4j.Slf4j;

/** {@link PaymentGateway}의 토스페이먼츠 구현이다. 토스 응답을 "승인", "확정된 거절", "결과 모름" 셋으로 나눈다(ADR 0025). */
@Slf4j
@Component
class TossPaymentGateway implements PaymentGateway {
    /** 4xx지만 결제가 실패했다는 뜻이 아닌 코드다. 이미 승인됐거나 처리 중일 수 있어 결과를 모르는 것으로 본다. */
    private static final Set<String> RESULT_UNKNOWN_CODES =
            Set.of("ALREADY_PROCESSED_PAYMENT", "ALREADY_PROCESSING_REQUEST", "IDEMPOTENT_REQUEST_PROCESSING");

    private static final String STATUS_DONE = "DONE";

    private final TossPaymentsApi api;
    private final String authorization;
    private final Clock clock;

    TossPaymentGateway(final TossPaymentsApi api, final TossPaymentsProperties properties, final Clock clock) {
        this.api = api;
        this.authorization = "Basic "
                + Base64.getEncoder().encodeToString((properties.secretKey() + ":").getBytes(StandardCharsets.UTF_8));
        this.clock = clock;
        if (properties.secretKey().isBlank()) {
            log.warn("payment.toss.secret-key가 비어 있다. 결제 승인은 토스가 401로 거절한다.");
        }
    }

    @Override
    public PaymentApproval approve(
            final String providerPaymentKey, final String orderKey, final long amount, final String idempotencyKey) {
        final TossPayment payment = call(() ->
                api.confirm(authorization, idempotencyKey, new ConfirmRequest(providerPaymentKey, orderKey, amount)));
        final @Nullable OffsetDateTime approvedAt = payment.approvedAt();
        if (!STATUS_DONE.equals(payment.status()) || approvedAt == null) {
            throw new PaymentResultUnknownException("승인 응답이 완료 상태가 아니다. status=" + payment.status(), null);
        }
        final LocalDateTime localApprovedAt =
                approvedAt.atZoneSameInstant(clock.getZone()).toLocalDateTime();
        return new PaymentApproval(payment.method(), localApprovedAt);
    }

    @Override
    public void cancel(final String providerPaymentKey, final String reason, final String idempotencyKey) {
        try {
            call(() -> api.cancel(authorization, idempotencyKey, providerPaymentKey, new CancelRequest(reason)));
        } catch (final PaymentRejectedException e) {
            // 승인된 결제의 취소가 거절되면 돈이 빠진 채 남는다. 실패로 덮지 않고 결과 모름으로 올려 보정 대상으로 남긴다.
            throw new PaymentResultUnknownException("토스가 결제 취소를 거절했다. code=" + e.getCode(), e);
        }
    }

    private TossPayment call(final Supplier<TossPayment> request) {
        try {
            return request.get();
        } catch (final HttpClientErrorException e) {
            final @Nullable TossError error = errorOf(e);
            if (error == null || RESULT_UNKNOWN_CODES.contains(error.code())) {
                throw new PaymentResultUnknownException(
                        "토스 응답 " + e.getStatusCode().value() + ", code=" + (error == null ? "없음" : error.code()), e);
            }
            throw new PaymentRejectedException(error.code(), error.message());
        } catch (final RestClientException e) {
            // 5xx·timeout·연결 실패. 토스가 처리했는지 모른다.
            throw new PaymentResultUnknownException("토스 호출 실패: " + e.getMessage(), e);
        }
    }

    private static @Nullable TossError errorOf(final HttpClientErrorException e) {
        try {
            return e.getResponseBodyAs(TossError.class);
        } catch (final RuntimeException parseFailure) {
            return null;
        }
    }
}
