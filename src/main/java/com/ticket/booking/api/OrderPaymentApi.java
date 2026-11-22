package com.ticket.booking.api;

import java.time.LocalDateTime;
import java.util.Optional;

/** payment가 결제를 주문 확정으로 잇는 booking 공개 계약이다(ADR 0025). 주문은 회원 본인 것만 다룬다. */
public interface OrderPaymentApi {
    /** 결제하려는 주문을 읽는다. 없거나 본인 주문이 아니면 비어 있다. 잠그지 않는다. */
    Optional<PayableOrder> findPayableOrder(String orderKey, long memberId, LocalDateTime now);

    /**
     * 결제 승인된 주문을 확정한다. 주문 행을 잠그고, 주문 좌석의 선점이 이 주문 것이고 기한 전일 때만 좌석을 판매 확정(RESERVED)하고 주문을 CONFIRMED로 바꾼다.
     *
     * <p>호출자 트랜잭션 안에서만 부른다. 결제 시도 기록과 같은 커밋에 들어가야 하기 때문이다. 확정할 수 없으면 {@link OrderNotConfirmableException}을 던진다.
     */
    void confirmPaidOrder(String orderKey, long memberId, LocalDateTime now);
}
