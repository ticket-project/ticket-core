package com.ticket.booking.seat.domain;

/** 회차 좌석 한 행의 회차 좌석 id와 물리 좌석 id다. 좌석 편성 캐시({@code PerformanceSeatIdsReader})가 15,000행을 담으므로 두 열만 읽는다. */
public record PerformanceSeatIdRow(Long performanceSeatId, Long seatId) {}
