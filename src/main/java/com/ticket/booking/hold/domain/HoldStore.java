package com.ticket.booking.hold.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import com.ticket.booking.seat.port.SeatStatusEvent;

/**
 * 선점의 Redis 표시 저장 포트다. 좌석을 판정하지 않는다 — 판정은 DB 좌석 선점이 한다(ADR 0023·0024). 선점 키는 남이 그 좌석을 선택하지 못하게 하고, 점유 조회와 좌석 알림에 쓰인다.
 * key 형식과 TTL 적용 방식은 구현이 정한다.
 *
 * <p>좌석 상태를 바꾸는 메서드는 변경과 알림 발행을 원자적으로 한다. 알림 순서가 상태가 바뀐 순서와 같다(ADR 0022).
 */
public interface HoldStore {
    /**
     * 커밋된 주문의 좌석을 선점으로 표시한다. 좌석마다 선점 키를 이 holdKey로 쓰고 점유 인덱스에 넣은 뒤, 이 회원의 선택 키는 지우고 {@code held}를 발행한다. 다른 회원의 선택 키는
     * 건드리지 않는다(그 회원은 주문 때 DB 선점에서 거절된다). 같은 값을 다시 써도 결과가 같아 재전달해도 된다.
     *
     * <p>표시는 DB 선점 기한과 같은 절대 시각에 풀린다. 비동기 처리나 재시도로 늦게 써도 기한을 넘겨 남지 않는다(ADR 0025). 그 시각이 Redis 시계로 이미 지났으면 아무것도 쓰지 않는다.
     *
     * @param expiresAt DB 좌석 선점 기한
     * @param held 좌석마다 보낼 HELD 알림. 좌석 목록은 이 알림의 seatId다
     * @return 표시했으면 {@code true}, 기한이 지나 건너뛰었으면 {@code false}
     */
    boolean markHeld(Long performanceId, String holdKey, Long memberId, Instant expiresAt, List<SeatStatusEvent> held);

    /**
     * 좌석에 아직 이 holdKey가 남아 있을 때만 지우고, 선택도 선점도 없는 좌석이면 좌석마다 {@code released}를 발행한다. 반복해도 그사이 다른 hold가 잡은 좌석은 건드리지 않는다.
     * hold 키가 이미 TTL로 풀린 좌석도 비어 있으면 알린다(주문 만료).
     *
     * @param released 좌석마다 보낼 RELEASED 알림. 좌석 목록은 이 알림의 seatId다
     */
    void release(Long performanceId, String holdKey, List<SeatStatusEvent> released);

    Set<Long> getHoldingSeatIds(Long performanceId);
}
