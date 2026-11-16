package com.ticket.booking.salespolicy.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

@SuppressWarnings("NonAsciiCharacters")
class HoldPolicyTest {
    @Test
    void maxSeatCount가_null이면_무제한이다() {
        HoldPolicy policy = new HoldPolicy(null, Duration.ofSeconds(600));

        assertThat(policy.maxSeatCount()).isNull();
        assertThat(policy.isOverMaxSeatCount(1_000)).isFalse();
    }

    @Test
    void maxSeatCount가_2이면_경계값을_허용한다() {
        HoldPolicy policy = new HoldPolicy(2, Duration.ofSeconds(600));

        assertThat(policy.isOverMaxSeatCount(2)).isFalse();
        assertThat(policy.isOverMaxSeatCount(3)).isTrue();
    }

    /** 기존 설정·시드가 쓰는 정수 초 입력은 그대로 통과한다. */
    @Test
    void 정수_초_입력은_그대로_보존된다() {
        assertThat(new HoldPolicy(4, Duration.ofSeconds(600)).holdDuration()).isEqualTo(Duration.ofSeconds(600));
        assertThat(new HoldPolicy(4, Duration.ofMinutes(10)).holdDuration()).isEqualTo(Duration.ofSeconds(600));
    }
}
