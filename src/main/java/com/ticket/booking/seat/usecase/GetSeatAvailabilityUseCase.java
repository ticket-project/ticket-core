package com.ticket.booking.seat.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.seat.domain.SeatOccupancy;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 회차의 등급별 잔여석을 조회한다.
 *
 * <p><b>DB 트랜잭션을 끌고 외부 작업을 하지 않는다.</b> 예전에는 클래스 전체가 {@code @Transactional(readOnly = true)}라 Redis 점유 조회와 show 모듈 호출이
 * booking DB connection을 쥔 채로 실행됐다 — Redis나 show가 느려지면 그만큼 connection pool이 묶인다. 지금은 트랜잭션 없이 판매 정책(1초 캐시)과 좌석 편성을
 * 각각 한 번 읽고, 그 뒤에 Redis와 show를 호출한다. {@code PerformanceSeat}에는 lazy 연관이 없어 트랜잭션 밖에서 읽어도 된다.
 */
@Service
@RequiredArgsConstructor
public class GetSeatAvailabilityUseCase {
    private final PerformanceSaleFinder performanceSaleFinder;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final PerformanceSaleInfoApi performanceSaleInfoApi;
    private final SeatOccupancy seatOccupancy;

    public record Input(Long performanceId) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
        }
    }

    public record Output(List<GradeResponse> grades) {}

    /** 그룹 key는 {@code performanceGradeId}다 — 변경 가능한 {@code gradeName}이 같아도 ID가 다르면 별개의 grade로 취급한다. */
    public record GradeResponse(
            Long performanceGradeId,
            String gradeCode,
            String gradeName,
            BigDecimal price,
            int sortOrder,
            long availableSeats) {}

    public Output execute(Input input) {
        // 판매 정책 조회는 회차 존재 확인을 겸한다. 예매 기간 차단은 하지 않는다 — 잔여석 조회는 접수 종료 후에도 가능해야 한다.
        performanceSaleFinder.requirePolicy(input.performanceId());
        // Redis 점유는 반영하지 않은 DB 시점의 좌석 편성이다.
        final List<PerformanceSeat> performanceSeats =
                performanceSeatRepository.findAllByPerformanceId(input.performanceId());
        if (performanceSeats.isEmpty()) {
            return new Output(List.of());
        }

        // Redis 점유 조회는 connection을 쥐지 않는다. show 표시값 조회는 show의 짧은 읽기 트랜잭션을 따로 연다(회차 단위 값은 캐시).

        final PerformanceSaleSnapshot saleSnapshot =
                performanceSaleInfoApi.getSaleSnapshot(input.performanceId(), Set.of());
        final Map<Long, Long> availableCountsByGrade =
                countAvailableSeatsByGrade(performanceSeats, seatOccupancy.occupiedSeatIds(input.performanceId()));

        final List<GradeResponse> grades = availableCountsByGrade.entrySet().stream()
                .map(entry -> toGradeResponse(entry.getKey(), entry.getValue(), saleSnapshot))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(GradeResponse::sortOrder))
                .toList();

        return new Output(grades);
    }

    /**
     * 등급별 잔여석을 센다. 그룹 key는 바뀔 수 있는 gradeName이 아니라 performanceGradeId다 — 표시 이름이 같아도 ID가 다른 등급을 합치지 않는다. 좌석이 하나도 남지 않은
     * 등급도 0으로 남긴다.
     */
    private Map<Long, Long> countAvailableSeatsByGrade(
            final List<PerformanceSeat> performanceSeats, final Set<Long> redisOccupiedSeatIds) {
        return performanceSeats.stream()
                .collect(Collectors.groupingBy(
                        PerformanceSeat::getPerformanceGradeId,
                        LinkedHashMap::new,
                        Collectors.summingLong(seat -> seat.getState() == PerformanceSeatState.AVAILABLE
                                        && !redisOccupiedSeatIds.contains(seat.getSeatId())
                                ? 1L
                                : 0L)));
    }

    private @Nullable GradeResponse toGradeResponse(
            final Long performanceGradeId, final Long availableSeats, final PerformanceSaleSnapshot saleSnapshot) {
        final PerformanceSaleSnapshot.GradeInfo gradeInfo =
                saleSnapshot.gradeInfoByPerformanceGradeId().get(performanceGradeId);
        if (gradeInfo == null) {
            return null;
        }
        return new GradeResponse(
                performanceGradeId,
                gradeInfo.gradeCode(),
                gradeInfo.gradeName(),
                gradeInfo.price(),
                gradeInfo.sortOrder(),
                availableSeats);
    }
}
