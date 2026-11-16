package com.ticket.booking.salespolicy.domain;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 새로운 주문·좌석 선택을 시작할 수 있는 예매 기간이다. Hold/Order의 {@code expiresAt}(이미 시작된 개별 주문의 완료 기한)과는 다른 개념이다 — 접수 종료 직전에 생성된
 * Order/Hold의 {@code expiresAt}을 이 window의 {@code closesAt}으로 잘라내지 않는다.
 */
@Getter
@Embeddable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BookingWindow {
    @Column(name = "order_opens_at", nullable = false)
    private LocalDateTime opensAt;

    @Column(name = "order_closes_at", nullable = false)
    private LocalDateTime closesAt;

    /** 운영 코드는 이 생성자를 쓰지 않는다(정책 행은 seed가 SQL로 넣는다). 시작이 마감보다 앞서야 한다는 규칙은 DB CHECK가 지킨다. */
    public BookingWindow(final LocalDateTime opensAt, final LocalDateTime closesAt) {
        this.opensAt = opensAt;
        this.closesAt = closesAt;
    }

    /** 마감 시각과 정확히 같은 순간은 접수 가능(OPEN)하다. */
    public BookingWindowStatus statusAt(final LocalDateTime now) {
        if (now.isBefore(opensAt)) {
            return BookingWindowStatus.BEFORE_OPEN;
        }
        if (now.isAfter(closesAt)) {
            return BookingWindowStatus.CLOSED;
        }
        return BookingWindowStatus.OPEN;
    }
}
