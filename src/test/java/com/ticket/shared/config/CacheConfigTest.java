package com.ticket.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;

import com.github.benmanes.caffeine.cache.Policy;
import com.ticket.shared.api.CacheNames;

/** 캐시별 만료·상한이 실제로 걸렸는지 본다. 등록이 빠지면 만료·상한 없는 캐시가 남거나 캐시가 없어 여기서 실패한다. */
@SuppressWarnings("NonAsciiCharacters")
class CacheConfigTest {
    private final CacheManager cacheManager = new CacheConfig().cacheManager();

    static Stream<Arguments> 캐시별_설정() {
        return Stream.of(
                Arguments.of(CacheNames.SALES_POLICY, Duration.ofSeconds(1), 1_000L, false),
                Arguments.of(CacheNames.PERFORMANCE_DISPLAY, Duration.ofMinutes(10), 1_000L, false),
                Arguments.of(CacheNames.VENUE_SEATS, Duration.ofMinutes(10), 60_000L, true),
                Arguments.of(CacheNames.SHOW_SEAT_MAP, Duration.ofMinutes(10), 10L, false),
                Arguments.of(CacheNames.PERFORMANCE_SEAT_IDS, Duration.ofMinutes(10), 150_000L, true),
                Arguments.of(CacheNames.SEAT_AVAILABILITY_BITS, Duration.ofSeconds(1), 64L, false),
                Arguments.of(CacheNames.OCCUPIED_SEATS, Duration.ofSeconds(1), 64L, false),
                Arguments.of(CacheNames.SHOW_VENUE_LAYOUT, Duration.ofMinutes(10), 100L, false));
    }

    @ParameterizedTest(name = "{0}: {1} 뒤 만료, 상한 {2}, 좌석 수 무게 {3}")
    @MethodSource("캐시별_설정")
    void 캐시마다_만료와_상한이_걸린다(
            final String name, final Duration ttl, final long maximum, final boolean weighted) {
        final CaffeineCache cache = (CaffeineCache) Objects.requireNonNull(cacheManager.getCache(name));
        final Policy<Object, Object> policy = cache.getNativeCache().policy();

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(ttl);
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(maximum);
        assertThat(policy.eviction().orElseThrow().isWeighted()).isEqualTo(weighted);
    }

    @Test
    void 등록하지_않은_이름으로는_캐시를_만들지_않는다() {
        assertThat(cacheManager.getCache("unknown")).isNull();
    }
}
