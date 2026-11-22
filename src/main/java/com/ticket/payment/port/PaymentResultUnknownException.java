package com.ticket.payment.port;

import org.jspecify.annotations.Nullable;

/** PG 호출 결과를 모른다(timeout, 연결 실패, PG 내부 오류, "처리 중" 응답). 돈이 빠졌을 수도 있으므로 실패로 단정하지 않는다. */
public final class PaymentResultUnknownException extends RuntimeException {
    public PaymentResultUnknownException(final String message, final @Nullable Throwable cause) {
        super(message, cause);
    }
}
