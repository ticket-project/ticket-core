package com.ticket.show.domain.show;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link DisplaySaleWindow#statusAt}이 {@link SaleDisplayStatus} 판정의 유일한 원본이다. {@code ShowQuerydslRepository}의 SQL 조건이
 * 같은 결론을 내는지는 {@code ShowQuerydslRepositoryTest}가 실제 조회 결과로 고정한다.
 */
@SuppressWarnings("NonAsciiCharacters")
class DisplaySaleWindowTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 20, 12, 0);

    static Stream<Arguments> windows() {
        return Stream.of(
                Arguments.of("시작과 종료가 모두 없음", null, null, SaleDisplayStatus.CLOSED),
                Arguments.of("시작만 없음", null, NOW.plusHours(1), SaleDisplayStatus.CLOSED),
                Arguments.of("종료만 없음", NOW.minusHours(1), null, SaleDisplayStatus.CLOSED),
                Arguments.of("판매 시작 전", NOW.plusMinutes(10), NOW.plusHours(1), SaleDisplayStatus.BEFORE_OPEN),
                Arguments.of("판매 기간 중", NOW.minusMinutes(10), NOW.plusMinutes(10), SaleDisplayStatus.ON_SALE),
                Arguments.of("판매 시작 시각과 같음", NOW, NOW.plusMinutes(10), SaleDisplayStatus.ON_SALE),
                Arguments.of("판매 종료 시각과 같음", NOW.minusMinutes(10), NOW, SaleDisplayStatus.ON_SALE),
                Arguments.of("판매 종료 후", NOW.minusHours(1), NOW.minusMinutes(10), SaleDisplayStatus.CLOSED));
    }

    @ParameterizedTest(name = "{0} → {3}")
    @MethodSource("windows")
    void 판매_창과_시각으로_표시_상태를_판정한다(
            final String description,
            final LocalDateTime startsAt,
            final LocalDateTime endsAt,
            final SaleDisplayStatus expected) {
        assertThat(new DisplaySaleWindow(startsAt, endsAt).statusAt(NOW)).isEqualTo(expected);
    }
}
