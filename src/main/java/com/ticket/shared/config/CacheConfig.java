package com.ticket.shared.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.shared.api.CacheNames;

/**
 * 로컬 캐시(Caffeine)를 켜고 캐시마다 유지 시간·상한을 정한다.
 *
 * <p><b>CacheManager를 직접 만든다.</b> Spring Boot의 자동 선택은 Redis를 Caffeine보다 먼저 고르는데, Redisson이 Spring Data Redis를 함께 가져오므로
 * 그대로 두면 캐시가 Redis로 간다. 목적이 Core CPU를 줄이는 것이라(gatling-test capacity-log 2026-10-22) Redis 왕복으로 바꾸면 효과가 없다.
 *
 * <p>{@code setCacheNames(List.of())}는 등록하지 않은 이름의 캐시를 만들지 않는 정적 모드만 켠다. 그래서 만료·상한 없는 캐시가 조용히 생기지 않는다.
 *
 * <p>판정 경로의 좌석 상태·회원·진행 중 주문은 캐시하지 않는다. 결제가 붙으면 좌석 상태가 바뀌어 이중 판매가 된다.
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig {

    @Bean
    public CacheManager cacheManager() {
        final CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of());
        // 판매 기간·대기열 변경은 서버마다 최대 1초 늦게 반영된다.
        register(
                manager,
                CacheNames.SALES_POLICY,
                Duration.ofSeconds(1),
                Caffeine.newBuilder().maximumSize(1_000));
        // 공연명·공연장 이름·회차 시작 시각·등급 표시값이 바뀌면 주문 표시값과 등급별 잔여석 조회에 최대 10분 옛 값이 남는다.
        // 주문 금액은 좌석 단가라 영향이 없다.
        register(
                manager,
                CacheNames.PERFORMANCE_DISPLAY,
                Duration.ofMinutes(10),
                Caffeine.newBuilder().maximumSize(1_000));
        // 공연장 좌석 수가 크게 달라 개수가 아니라 좌석 수로 상한을 둔다. 좌석을 더하면 그 좌석의 주문은 최대 10분 실패한다.
        // 공연장 하나가 좌석 수만큼 무게를 갖는다. 15,000석 공연장 4개를 담는다.
        register(
                manager,
                CacheNames.VENUE_SEATS,
                Duration.ofMinutes(10),
                Caffeine.newBuilder()
                        .maximumWeight(60_000)
                        .weigher((final Object venueId, final Object seats) -> ((Map<?, ?>) seats).size()));
        // 좌석 배치도의 등급 이름·가격·좌표가 바뀌면 화면에 최대 10분 옛 값이 보인다. 주문 금액은 주문 때 좌석 단가로 정해 영향이 없다.
        // 15,000석 배치도 하나가 JSON·gzip 합쳐 약 2.4MB다. 동시에 판매하는 인기 공연 수만큼만 담는다.
        register(
                manager,
                CacheNames.SHOW_SEAT_MAP,
                Duration.ofMinutes(10),
                Caffeine.newBuilder().maximumSize(10));
        // 판매 편성에 좌석을 더하면 그 좌석은 좌석 상태 응답에 최대 10분 없다. 상태(판매 확정·점유)는 요청마다 읽는다.
        // 회차 하나가 좌석 수만큼 무게를 갖는다. 15,000석 회차 10개를 담는다.
        register(
                manager,
                CacheNames.PERFORMANCE_SEAT_IDS,
                Duration.ofMinutes(10),
                Caffeine.newBuilder()
                        .maximumWeight(150_000)
                        .weigher((final Object performanceId, final Object seats) -> ((List<?>) seats).size()));
        // 좌석 화면의 고를 수 있는 좌석 표시가 최대 1초 늦다. 바뀐 좌석은 WebSocket이 따로 알리고 판정은 이 값을 보지 않는다.
        // 15,000석 회차 하나가 약 2KB다. 1초 안에 동시에 보는 회차 수보다 넉넉하면 된다.
        register(
                manager,
                CacheNames.SEAT_AVAILABILITY_BITS,
                Duration.ofSeconds(1),
                Caffeine.newBuilder().maximumSize(64));
        // 좌석 화면의 점유 좌석 표시가 최대 1초 늦다. 바뀐 좌석은 WebSocket이 따로 알리고 판정은 이 값을 보지 않는다.
        // 점유가 9,000석이면 목록 하나가 수십 KB다. 1초 안에 동시에 보는 회차 수보다 넉넉하면 된다.
        register(
                manager,
                CacheNames.OCCUPIED_SEATS,
                Duration.ofSeconds(1),
                Caffeine.newBuilder().maximumSize(64));
        // 공연장 이름·좌석 그림 크기가 바뀌면 화면에 최대 10분 옛 값이 보인다. 판정에는 쓰지 않는다.
        // 값 하나가 이름과 숫자 셋이라 작다. 동시에 판매하는 공연 수보다 넉넉하면 된다.
        register(
                manager,
                CacheNames.SHOW_VENUE_LAYOUT,
                Duration.ofMinutes(10),
                Caffeine.newBuilder().maximumSize(100));
        return manager;
    }

    /** 상한을 붙인 {@code bounded}에 쓴 뒤 {@code ttl}이 지나면 버리는 만료와 적중률 기록을 더해 등록한다. */
    private static void register(
            final CaffeineCacheManager manager,
            final String name,
            final Duration ttl,
            final Caffeine<Object, Object> bounded) {
        manager.registerCustomCache(
                name, bounded.expireAfterWrite(ttl).recordStats().build());
    }
}
