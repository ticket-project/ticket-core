package com.ticket.payment.exception;

import org.jspecify.annotations.Nullable;

import com.ticket.shared.exception.TicketException;

/** payment 업무 오류다. HTTP 상태는 {@code PaymentExceptionHandler}가 오류 코드로 정한다. */
public final class PaymentException extends TicketException {
    public PaymentException(final PaymentErrorCode errorCode) {
        this(errorCode, null);
    }

    /** {@code data}는 응답 {@code error.data}로 나간다. E9004는 PG가 준 거절 코드·문구를 담는다. */
    public PaymentException(final PaymentErrorCode errorCode, final @Nullable Object data) {
        super(errorCode, errorCode.getMessage(), data);
    }

    @Override
    public PaymentErrorCode getErrorCode() {
        return (PaymentErrorCode) super.getErrorCode();
    }
}
