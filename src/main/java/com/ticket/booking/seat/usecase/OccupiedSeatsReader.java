package com.ticket.booking.seat.usecase;

import java.util.List;
import java.util.TreeSet;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.SeatOccupancy;
import com.ticket.shared.api.CacheNames;
import com.ticket.show.api.PerformanceSummaryApi;
import com.ticket.show.api.PerformanceSummarySnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 회차의 점유 좌석 목록과 회차 요약을 회차별로 1초 재사용한다({@link CacheNames#OCCUPIED_SEATS}). {@code @Cacheable} 프록시가 걸리도록 use case와 다른 빈으로
 * 둔다.
 *
 * <p>목록을 만들려면 Redis의 선택·선점 목록을 통째로 읽어야 한다. 점유가 9,000석쯤 쌓이면 한 번에 약 40KB라 사용자마다 읽으면 단일 스레드인 Redis가 이 일에 묶인다 (gatling-test
 * capacity-log P-014). 화면 표시용이라 1초 늦어도 된다. {@code sync = true}라 같은 회차를 동시에 놓친 요청은 먼저 읽은 목록을 기다려 쓴다.
 */
@Component
@RequiredArgsConstructor
public class OccupiedSeatsReader {
    private final PerformanceSeatRepository performanceSeatRepository;
    private final SeatOccupancy seatOccupancy;
    private final PerformanceSummaryApi performanceSummaryApi;

    /** DB의 판매 확정 좌석과 Redis의 선택·선점 좌석의 합집합(seatId 오름차순)과 회차 요약. */
    public record Snapshot(List<Long> seatIds, PerformanceSummarySnapshot summary) {}

    @Cacheable(cacheNames = CacheNames.OCCUPIED_SEATS, key = "#performanceId", sync = true)
    public Snapshot read(final long performanceId) {
        final TreeSet<Long> occupiedSeatIds =
                new TreeSet<>(performanceSeatRepository.findReservedSeatIds(performanceId));
        occupiedSeatIds.addAll(seatOccupancy.occupiedSeatIds(performanceId));
        return new Snapshot(List.copyOf(occupiedSeatIds), performanceSummaryApi.getPerformanceSummary(performanceId));
    }
}
