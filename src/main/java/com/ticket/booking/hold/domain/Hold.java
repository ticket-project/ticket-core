package com.ticket.booking.hold.domain;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 좌석 선점(hold) 한 건이다. 결제를 기다리는 동안 좌석을 한 주문에 묶는다. 원본과 판정은
 * DB({@code performance_seats.held_by_hold_key}·{@code held_until})이고 Redis 선점 키는 커밋 뒤 쓰는 화면 표시다(ADR 0023·0024).
 *
 * <p>{@code expiresAt}은 주문 만료 시각이자 DB 선점 기한이다. Redis 선점 표시는 같은 유지 시간을 스크립트 실행 시각부터 적용하므로 이 시각보다 조금 늦게 풀린다.
 */
public record Hold(String holdKey, Long memberId, Long performanceId, List<Long> seatIds, LocalDateTime expiresAt) {}
