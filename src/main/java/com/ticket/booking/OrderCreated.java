package com.ticket.booking;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * 주문이 PENDING으로 만들어졌다는 사실을 알리는 도메인 이벤트다. 주문 생성은 더는 발행하지 않고, 커밋 뒤 요청 스레드가 Redis 선점 표시를 직접 쓴다(ADR 0026). 롤링 배포 중 앞 버전 서버가
 * 주문 저장 트랜잭션에서 남긴 publication을 listener가 읽어 비우도록 클래스 이름과 필드를 그대로 둔다(ADR 0025). listener는 이 값만으로 Redis 선점 표시를 쓰고 주문을 다시
 * 읽지 않는다.
 *
 * <p>entity, lazy proxy, repository, exception은 담지 않는다. 주문 좌석은 생성 뒤 바뀌지 않으므로 늦게 처리돼도 같은 값이다.
 *
 * <p>클래스 이름과 필드는 2026-11-06 전에 저장된 publication과 같다. 그 publication(schema 1·2)에는 {@code holdExpiresAt}이 없어 null로 읽히고,
 * listener는 그런 주문을 이미 끝난 것으로 보고 건너뛴다(선점 시간은 수십 분 이하다).
 *
 * @param eventId 이 발행의 고유 식별자. listener는 보지 않는다 — 재전달은 선점 표시가 같은 값을 다시 쓰는 것으로 흡수한다
 * @param schemaVersion 이벤트 payload 스키마 버전. 선점 기한을 담은 것이 3이다
 * @param holdKey 이 주문이 잡은 선점의 key
 * @param performanceSeatIds 이 주문이 잡은 PerformanceSeat 식별자 목록
 * @param occurredAt 주문을 만든 시각
 * @param performanceId 주문한 회차. schema 1이면 null
 * @param seatIds 물리 좌석 id. 좌석 번호순이다. schema 1이면 비어 있다
 * @param performanceSeatIdBySeatId 물리 좌석 id → PerformanceSeat id. schema 1이면 비어 있다
 * @param holdExpiresAt DB 좌석 선점 기한. Redis 선점 표시는 이 시각에 풀린다. schema 1·2면 null
 */
public record OrderCreated(
        UUID eventId,
        int schemaVersion,
        long orderId,
        long memberId,
        String holdKey,
        Set<Long> performanceSeatIds,
        Instant occurredAt,
        @Nullable Long performanceId,
        List<Long> seatIds,
        Map<Long, Long> performanceSeatIdBySeatId,
        @Nullable Instant holdExpiresAt) {
    public static final int SCHEMA_VERSION = 3;

    public OrderCreated {
        performanceSeatIds = Set.copyOf(performanceSeatIds);
        // schema 1 JSON에는 아래 두 값이 없어 null로 들어온다.
        seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
        performanceSeatIdBySeatId =
                performanceSeatIdBySeatId == null ? Map.of() : Map.copyOf(performanceSeatIdBySeatId);
    }
}
