package com.ticket.booking.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.ticket.booking.exception.AdmissionErrorCode;
import com.ticket.booking.exception.AdmissionTokenException;
import com.ticket.booking.salespolicy.domain.BookingWindow;
import com.ticket.booking.salespolicy.domain.HoldPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.salespolicy.domain.QueueMode;
import com.ticket.booking.salespolicy.domain.QueuePolicy;
import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;

/** 입장권 검증을 끄는 설정 없이, 회차의 대기열 정책만으로 토큰 검증 여부가 갈리는지 본다. */
@SuppressWarnings("NonAsciiCharacters")
class BookingEntryGuardTest {
    private static final long PERFORMANCE_ID = 20L;
    private static final long MEMBER_ID = 10L;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 6, 19, 9, 0);

    private final PerformanceSaleFinder performanceSaleFinder = mock(PerformanceSaleFinder.class);
    private final BookingEntryGuard guard = new BookingEntryGuard(
            performanceSaleFinder,
            new JwtAdmissionVerifier(
                    new AdmissionTokenProperties("ticket-queue", "ticket-api", "12345678901234567890123456789012"),
                    Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC)));

    @Test
    void 대기열을_끈_회차는_입장권_없이_통과한다() {
        final PerformanceSalesPolicy policy = policy(QueueMode.FORCE_OFF);
        when(performanceSaleFinder.requirePolicy(PERFORMANCE_ID)).thenReturn(policy);

        assertThat(guard.check(PERFORMANCE_ID, MEMBER_ID, null, NOW)).isSameAs(policy);
    }

    @Test
    void 대기열이_필요한_회차는_입장권이_없으면_거부한다() {
        when(performanceSaleFinder.requirePolicy(PERFORMANCE_ID)).thenReturn(policy(QueueMode.FORCE_ON));

        assertThatThrownBy(() -> guard.check(PERFORMANCE_ID, MEMBER_ID, null, NOW))
                .isInstanceOfSatisfying(
                        AdmissionTokenException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(AdmissionErrorCode.E8000));
    }

    private static PerformanceSalesPolicy policy(final QueueMode queueMode) {
        return new PerformanceSalesPolicy(
                PERFORMANCE_ID,
                new BookingWindow(NOW.minusDays(1), NOW.plusDays(1)),
                new HoldPolicy(4, Duration.ofSeconds(300)),
                new QueuePolicy(queueMode, null));
    }
}
