package com.ticket.booking.seat.domain;

import java.math.BigDecimal;

/**
 * 주문 생성에서 임대에 성공한 판매 좌석이다({@link PerformanceSeatRepository#leaseAvailableSeats}의 {@code RETURNING} 행). 주문 좌석에 남길 단가·등급과
 * HELD 알림에 쓸 두 id만 담는다. 임대가 판매 가능 확인과 이 값 읽기를 함께 하므로 주문 생성은 좌석을 따로 읽지 않는다.
 */
public interface LeasedSeat {
    /** 판매 좌석 id(performance_seats.id). */
    Long getId();

    /** 공연장 좌석 id(venue의 Seat). */
    Long getSeatId();

    Long getPerformanceGradeId();

    /** 판매 좌석에 확정된 단가다. 주문 금액은 이 값으로만 계산한다(ADR 0005). */
    BigDecimal getUnitPrice();
}
