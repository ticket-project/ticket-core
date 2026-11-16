package com.ticket.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;

import com.github.benmanes.caffeine.cache.Policy;
import com.ticket.shared.api.CacheNames;

/** 캐시별 설정이 실제로 걸렸는지 본다. setCacheNames와 registerCustomCache의 순서가 바뀌면 만료·상한 없는 기본 캐시가 남아 여기서 실패한다. */
@SuppressWarnings("NonAsciiCharacters")
class CacheConfigTest {
    private final CacheManager cacheManager = new CacheConfig().cacheManager();

    @Test
    void 판매_정책은_1초_뒤_만료되고_개수_상한이_있다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.SALES_POLICY);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(1_000);
    }

    @Test
    void 회차_표시값은_10분_뒤_만료되고_개수_상한이_있다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.PERFORMANCE_DISPLAY);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(1_000);
    }

    @Test
    void 공연장_좌석은_10분_뒤_만료되고_좌석_수로_상한을_둔다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.VENUE_SEATS);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.eviction().orElseThrow().isWeighted()).isTrue();
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(60_000);
    }

    @Test
    void 공연_좌석_배치도는_10분_뒤_만료되고_10개까지_담는다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.SHOW_SEAT_MAP);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(10);
    }

    @Test
    void 회차_좌석_ID_목록은_10분_뒤_만료되고_좌석_수로_상한을_둔다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.PERFORMANCE_SEAT_IDS);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.eviction().orElseThrow().isWeighted()).isTrue();
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(150_000);
    }

    @Test
    void 좌석_가용_비트는_1초_뒤_만료되고_64개까지_담는다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.SEAT_AVAILABILITY_BITS);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(64);
    }

    @Test
    void 점유_좌석_목록은_1초_뒤_만료되고_64개까지_담는다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.OCCUPIED_SEATS);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(64);
    }

    @Test
    void 공연장_레이아웃은_10분_뒤_만료되고_100개까지_담는다() {
        final Policy<Object, Object> policy = policyOf(CacheNames.SHOW_VENUE_LAYOUT);

        assertThat(policy.expireAfterWrite().orElseThrow().getExpiresAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.eviction().orElseThrow().getMaximum()).isEqualTo(100);
    }

    @Test
    void 등록하지_않은_이름으로는_캐시를_만들지_않는다() {
        assertThat(cacheManager.getCache("unknown")).isNull();
    }

    private Policy<Object, Object> policyOf(final String name) {
        final CaffeineCache cache = (CaffeineCache) Objects.requireNonNull(cacheManager.getCache(name));
        return cache.getNativeCache().policy();
    }
}
