package com.ticket.booking.api;

import java.math.BigDecimal;

/**
 * 결제하려는 주문의 값이다. {@code totalAmount}는 주문 생성 때 좌석 단가로 만든 서버 금액이라 결제 금액의 유일한 기준이다.
 *
 * @param payable 조회 시각에 결제 대기(PENDING)이고 만료 시각 전인지. 확정 시점에 다시 판정하므로 결제 전 거절에만 쓴다.
 */
public record PayableOrder(long orderId, BigDecimal totalAmount, boolean payable) {}
