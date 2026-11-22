package com.ticket.payment.port;

import java.util.Objects;

/** PG가 결제를 거절했다(카드 거절, 인증 만료 등). 돈은 빠지지 않았다. {@code code}와 메시지는 PG가 준 값이다. */
public final class PaymentRejectedException extends RuntimeException {
    private final String code;

    public PaymentRejectedException(final String code, final String message) {
        super(Objects.requireNonNull(message, "message"), null, false, false);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /** 생성자가 메시지를 반드시 받으므로 null이 아니다. */
    @Override
    public String getMessage() {
        return Objects.requireNonNull(super.getMessage());
    }
}
