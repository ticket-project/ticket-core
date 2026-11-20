package com.ticket.booking.seat.domain;

/** 좌석 선택 판정이 읽는 회차 좌석 한 행의 세 열이다. 판정에 필요한 열만 읽는다. */
public record PerformanceSeatStateRow(Long performanceSeatId, Long seatId, PerformanceSeatState state) {}
