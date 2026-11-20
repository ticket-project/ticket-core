package com.ticket.booking.seat.domain;

/**
 * 회차 좌석 한 행의 회차 좌석 id와 물리 좌석 id다. 좌석 편성 캐시({@code PerformanceSeatIdsReader})가 15,000행을 담으므로 두 열만 읽는다.
 *
 * <p>15,000석 회차를 엔티티로 읽으면 11개 열을 받아 엔티티 15,000개로 바꾸는 동안 DB 연결을 쥔다. 부하 측정에서 DB 실행은 8.8ms인데 Core 쪽 호출은 36~42ms였고, 그 차이가
 * 연결 풀을 채우는 가장 큰 몫이었다(gatling-test capacity-log P-008).
 */
public record PerformanceSeatIdRow(Long performanceSeatId, Long seatId) {}
