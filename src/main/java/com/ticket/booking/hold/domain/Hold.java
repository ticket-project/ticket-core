package com.ticket.booking.hold.domain;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 좌석 선점(hold)이다. 판매 정합성의 최종 판정은 DB 좌석 임대가 한다(ADR 0023).
 *
 * <p>{@code expiresAt}은 주문 만료 시각이자 DB 임대 기한이다. Redis TTL은 저장소가 따로 받은 유효 시간을 스크립트 실행 시각부터 적용하므로 이 시각보다 조금 늦게 풀린다.
 */
public record Hold(String holdKey, Long memberId, Long performanceId, List<Long> seatIds, LocalDateTime expiresAt) {}
