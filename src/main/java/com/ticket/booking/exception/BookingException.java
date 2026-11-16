package com.ticket.booking.exception;

import com.ticket.shared.exception.TicketException;

/**
 * booking 업무 오류다. 공개 문구는 {@link BookingErrorCode}가 갖고, HTTP 상태는 예외가 아니라 handler가 오류 코드로 정한다(BookingExceptionHandler).
 */
public final class BookingException extends TicketException {
    public BookingException(final BookingErrorCode errorCode) {
        super(errorCode, errorCode.getMessage(), null);
    }

    @Override
    public BookingErrorCode getErrorCode() {
        return (BookingErrorCode) super.getErrorCode();
    }
}
