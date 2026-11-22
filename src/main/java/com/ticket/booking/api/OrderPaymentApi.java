package com.ticket.booking.api;

import java.time.LocalDateTime;
import java.util.Optional;

/** payment가 결제를 주문 확정으로 잇는 booking 공개 계약이다(ADR 0025). 주문은 회원 본인 것만 다룬다. */
public interface OrderPaymentApi {
    /** 결제하려는 주문을 읽는다. 없거나 본인 주문이 아니면 비어 있다. 잠그지 않는다. */
    Optional<PayableOrder> findPayableOrder(String orderKey, long memberId, LocalDateTime now);

    /**
     * 결제 승인된 주문을 CONFIRMED로, 주문 좌석을 판매 확정(RESERVED)으로 바꾼다. 결제 시도 기록과 같은 커밋에 들어가야 하므로 호출자 트랜잭션 안에서만 부른다. 확정할 수 없으면
     * {@link OrderNotConfirmableException}을 던진다.
     */
    void confirmPaidOrder(String orderKey, long memberId, LocalDateTime now);
}
