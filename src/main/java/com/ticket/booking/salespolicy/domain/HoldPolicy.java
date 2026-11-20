package com.ticket.booking.salespolicy.domain;

import java.time.Duration;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import org.jspecify.annotations.Nullable;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * 회차 하나가 허용하는 Hold 정책이다. DB에는 {@code holdDurationSeconds}로 단위를 명시해 저장하고, 도메인에서는 {@link Duration}으로 다룬다 — {@code Integer
 * holdTime}처럼 단위를 숨기는 이름은 두지 않는다.
 */
@Embeddable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class HoldPolicy {
    @Column(name = "max_hold_seat_count")
    private @Nullable Integer maxSeatCount;

    @Column(name = "hold_duration_seconds", nullable = false)
    private long holdDurationSeconds;

    /** 운영 코드는 이 생성자를 쓰지 않는다(정책 행은 seed가 SQL로 넣는다). 한도 2 이상 또는 null, 유효 시간 0초 초과는 DB CHECK가 지킨다. 1초 미만은 버린다. */
    public HoldPolicy(final @Nullable Integer maxSeatCount, final Duration holdDuration) {
        this.maxSeatCount = maxSeatCount;
        this.holdDurationSeconds = holdDuration.getSeconds();
    }

    public @Nullable Integer maxSeatCount() {
        return maxSeatCount;
    }

    public Duration holdDuration() {
        return Duration.ofSeconds(holdDurationSeconds);
    }

    public boolean isOverMaxSeatCount(final long requestedSeatCount) {
        return maxSeatCount != null && requestedSeatCount > maxSeatCount;
    }
}
