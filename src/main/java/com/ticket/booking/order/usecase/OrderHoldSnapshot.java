package com.ticket.booking.order.usecase;

import java.util.List;
import java.util.Map;

/**
 * hold 후속 처리에 필요한 주문 정보만 담은 값이다. 짧은 읽기 트랜잭션 안에서 완전히 채워지므로, 트랜잭션 밖의 Redis·WebSocket 작업이 lazy 연관을 다시 건드릴 일이 없다.
 *
 * @param holdKey 주문이 잡았던 hold의 key. 이벤트에 hold key가 없는 만료 묶음 후처리가 쓴다
 * @param seatIds 물리 좌석 id. OrderSeat의 {@code id ASC} 정렬을 그대로 유지한다
 */
public record OrderHoldSnapshot(
        Long performanceId, String holdKey, List<Long> seatIds, Map<Long, Long> performanceSeatIdBySeatId) {
    public OrderHoldSnapshot {
        seatIds = List.copyOf(seatIds);
        performanceSeatIdBySeatId = Map.copyOf(performanceSeatIdBySeatId);
    }
}
