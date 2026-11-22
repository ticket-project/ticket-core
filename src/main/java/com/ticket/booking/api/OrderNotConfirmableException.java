package com.ticket.booking.api;

/**
 * 결제한 주문을 확정할 수 없다. 결제 대기가 아니거나, 만료 시각이 지났거나, 주문 좌석의 선점이 이 주문 것이 아니다. 던지면 호출자 트랜잭션이 롤백되므로 좌석이 일부만 판매 확정되지 않는다.
 * 호출자(payment)는 이 예외를 받으면 승인된 결제를 취소한다(ADR 0025).
 *
 * <p>예상한 실패라 스택 트레이스를 만들지 않는다.
 */
public final class OrderNotConfirmableException extends RuntimeException {
    public OrderNotConfirmableException(final String message) {
        super(message, null, false, false);
    }
}
