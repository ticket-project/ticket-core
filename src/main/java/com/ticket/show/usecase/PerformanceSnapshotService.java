package com.ticket.show.usecase;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.show.api.PerformanceLayoutApi;
import com.ticket.show.api.PerformanceLayoutSnapshot;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;
import com.ticket.show.domain.Grade;
import com.ticket.show.domain.performance.PerformanceGrade;
import com.ticket.show.domain.performance.PerformanceRepository;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSeatLookupApi;
import com.ticket.venue.api.VenueSeatSnapshot;
import com.ticket.venue.api.VenueSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * booking이 쓰는 {@link PerformanceSaleInfoApi}(주문 표시값·등급별 잔여석)와 {@link PerformanceLayoutApi}(정적 seat-map)의 show 소유 구현이다.
 * 둘 다 회차 단위 표시값(공연·회차·등급)을 {@link PerformanceSaleHeaderReader}에서 꺼내고 venue 값을 붙여 booking에게 scalar snapshot만 넘긴다.
 *
 * <p>venue 조합(venue 이름·좌석 주소·seat-map 좌표)은 이 application 계층이 한다 — local 조회({@link ShowQuerydslRepository})는 show 자기 DB만
 * 본다.
 */
@Service
@RequiredArgsConstructor
public class PerformanceSnapshotService implements PerformanceSaleInfoApi, PerformanceLayoutApi {
    private final PerformanceRepository performanceRepository;
    private final VenueLookupApi venueLookupApi;
    private final VenueSeatLookupApi venueSeatLookupApi;
    private final PerformanceSaleHeaderReader performanceSaleHeaderReader;

    /** 회차 단위 값은 {@link PerformanceSaleHeaderReader}가 회차별로, 좌석 라벨은 venue가 공연장별로 재사용한다. */
    @Override
    @Transactional(readOnly = true)
    public PerformanceSaleSnapshot getSaleSnapshot(final long performanceId, final Set<Long> seatIds) {
        final PerformanceSaleHeaderReader.Header header = performanceSaleHeaderReader.read(performanceId);

        final Map<Long, PerformanceSaleSnapshot.SeatInfo> seatInfoBySeatId =
                venueSeatLookupApi.findSeats(header.venueId(), seatIds).stream()
                        .collect(Collectors.toMap(VenueSeatSnapshot::seatId, PerformanceSnapshotService::toSeatInfo));

        return new PerformanceSaleSnapshot(
                performanceId,
                header.showId(),
                header.showTitle(),
                header.venueId(),
                header.venueName(),
                header.performanceStartTime(),
                seatInfoBySeatId,
                header.gradeInfoByPerformanceGradeId());
    }

    /**
     * 회차·공연·등급 표시값은 주문 표시값과 같은 {@link PerformanceSaleHeaderReader}(회차별 10분 재사용)에서 꺼낸다. 공연장 배치·좌석 좌표는 venue가 준다.
     *
     * <p>트랜잭션을 남겨 둔다. 캐시를 채우는 요청이 이미 쥔 connection으로 읽게 해, {@code sync = true}로 기다리는 다른 요청이 connection을 다 쥔 채 적재 요청이
     * 새 connection을 기다리는 고리(gatling-test capacity-log P-022)를 만들지 않는다 — {@link #getSaleSnapshot}과 같은 조건이다.
     */
    @Override
    @Transactional(readOnly = true)
    public PerformanceLayoutSnapshot getVenueLayout(final long performanceId) {
        final PerformanceSaleHeaderReader.Header header = performanceSaleHeaderReader.read(performanceId);
        final VenueSnapshot venue = venueLookupApi.getVenueSnapshot(header.venueId());

        final Map<Long, PerformanceLayoutSnapshot.SeatLayout> seatLayoutBySeatId =
                venueSeatLookupApi.findAllSeatLayouts(header.venueId()).stream()
                        .collect(Collectors.toMap(VenueSeatSnapshot::seatId, PerformanceSnapshotService::toSeatLayout));

        return new PerformanceLayoutSnapshot(
                performanceId,
                header.venueId(),
                venue.name(),
                venue.seatMapLayout().viewBoxWidth(),
                venue.seatMapLayout().viewBoxHeight(),
                venue.seatMapLayout().seatDiameter(),
                seatLayoutBySeatId,
                header.gradeInfoByPerformanceGradeId().values().stream()
                        .collect(Collectors.toMap(
                                PerformanceSaleSnapshot.GradeInfo::performanceGradeId,
                                grade -> new PerformanceLayoutSnapshot.GradeLayout(
                                        grade.performanceGradeId(),
                                        grade.gradeCode(),
                                        grade.gradeName(),
                                        grade.sortOrder()))));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Long> findRepresentativePerformanceId(final long showId) {
        return performanceRepository.findRepresentativePerformanceIdByShowId(showId);
    }

    /** 회차의 PerformanceGrade와 그 Grade다. */
    public record GradeRow(PerformanceGrade performanceGrade, Grade grade) {}

    private static PerformanceSaleSnapshot.SeatInfo toSeatInfo(final VenueSeatSnapshot address) {
        return new PerformanceSaleSnapshot.SeatInfo(
                address.seatId(), address.floor(), address.section(), address.rowNo(), address.seatNo());
    }

    private static PerformanceLayoutSnapshot.SeatLayout toSeatLayout(final VenueSeatSnapshot layout) {
        return new PerformanceLayoutSnapshot.SeatLayout(
                layout.seatId(),
                layout.floor(),
                layout.section(),
                layout.rowNo(),
                layout.seatNo(),
                layout.x(),
                layout.y());
    }
}
