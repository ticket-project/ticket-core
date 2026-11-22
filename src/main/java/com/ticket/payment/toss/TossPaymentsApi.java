package com.ticket.payment.toss;

import java.time.OffsetDateTime;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 토스페이먼츠 코어 API(결제 승인·취소) 클라이언트다. base-url·timeout은 {@code spring.http.serviceclient.toss}가 정한다.
 *
 * <p>인증은 시크릿 키 뒤에 {@code :}을 붙여 base64로 인코딩한 Basic 헤더다. {@code Idempotency-Key}의 쓰임은 ADR 0025 결정 8, 토스 규격은
 * https://docs.tosspayments.com/reference/using-api/authorization 이다.
 */
@HttpExchange("/v1/payments")
public interface TossPaymentsApi {
    @PostExchange("/confirm")
    TossPayment confirm(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ConfirmRequest request);

    @PostExchange("/{paymentKey}/cancel")
    TossPayment cancel(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @PathVariable String paymentKey,
            @RequestBody CancelRequest request);

    /** {@code orderId}는 토스 쪽 이름이고 값은 우리 주문 키다. */
    record ConfirmRequest(String paymentKey, String orderId, long amount) {}

    record CancelRequest(String cancelReason) {}

    /** 토스 Payment 객체 중 쓰는 필드만 읽는다. {@code status}가 {@code DONE}이면 승인 완료다. */
    record TossPayment(
            String paymentKey,
            String status,
            @Nullable String method,
            @Nullable OffsetDateTime approvedAt) {}

    /** 토스 오류 응답 본문이다. */
    record TossError(String code, String message) {}
}
