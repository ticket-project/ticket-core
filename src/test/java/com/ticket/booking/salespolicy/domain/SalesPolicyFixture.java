package com.ticket.booking.salespolicy.domain;

import java.time.Duration;
import java.time.LocalDateTime;

/** 좌석 화면·선택 use case 테스트가 함께 쓰는 회차 판매 정책이다. 1인 4석, 선점 300초, 대기열은 끄거나 강제로 켠다. */
public final class SalesPolicyFixture {
    private SalesPolicyFixture() {}

    public static PerformanceSalesPolicy policy(
            final long performanceId,
            final LocalDateTime opensAt,
            final LocalDateTime closesAt,
            final boolean queueRequired) {
        return new PerformanceSalesPolicy(
                performanceId,
                new BookingWindow(opensAt, closesAt),
                new HoldPolicy(4, Duration.ofSeconds(300)),
                queueRequired ? new QueuePolicy(QueueMode.FORCE_ON, null) : new QueuePolicy(null, null));
    }
}
