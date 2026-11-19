package com.ticket.booking.order.usecase;

import java.util.List;

/**
 * hold 후속 처리에 필요한 주문 정보만 담은 값이다. 짧은 읽기 트랜잭션 안에서 완전히 채워지므로, 트랜잭션 밖의 Redis·WebSocket 작업이 lazy 연관을 다시 건드릴 일이 없다.
 *
 * @param holdKey 주문이 잡았던 hold의 key
 * @param seats 주문 좌석. OrderSeat의 {@code id ASC} 정렬을 그대로 유지한다
 */
public record OrderHoldSnapshot(Long performanceId, String holdKey, List<Seat> seats) {
    public OrderHoldSnapshot {
        seats = List.copyOf(seats);
    }

    /** 해제 알림에 싣는 회차 좌석 id와 물리 좌석 id다. */
    public record Seat(Long performanceSeatId, Long seatId) {}
}
