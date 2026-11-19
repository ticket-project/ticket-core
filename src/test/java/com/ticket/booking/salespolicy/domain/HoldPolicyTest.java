package com.ticket.booking.salespolicy.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

@SuppressWarnings("NonAsciiCharacters")
class HoldPolicyTest {
    @Test
    void maxSeatCount가_2이면_경계값을_허용한다() {
        HoldPolicy policy = new HoldPolicy(2, Duration.ofSeconds(600));

        assertThat(policy.isOverMaxSeatCount(2)).isFalse();
        assertThat(policy.isOverMaxSeatCount(3)).isTrue();
    }

}
