package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.shared.exception.NotFoundException;
import com.ticket.show.api.PerformanceLayoutSnapshot;
import com.ticket.show.api.PerformanceSaleSnapshot;
import com.ticket.show.domain.Grade;
import com.ticket.show.domain.performance.PerformanceGrade;
import com.ticket.show.domain.performance.PerformanceRepository;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.show.usecase.PerformanceSnapshotService.GradeRow;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSeatLookupApi;
import com.ticket.venue.api.VenueSeatSnapshot;
import com.ticket.venue.api.VenueSnapshot;

/**
 * 주문 표시값({@code getSaleSnapshot})과 회차 seat-map({@code getVenueLayout})이 같은 회차 표시값에 venue 값을 붙이는지 본다. 캐시는 끈 채 실제 reader를
 * 쓴다.
 */
@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class PerformanceSnapshotServiceTest {
    @Mock
    private PerformanceRepository performanceRepository;

    @Mock
    private ShowQuerydslRepository showQuerydslRepository;

    @Mock
    private VenueLookupApi venueLookupApi;

    @Mock
    private VenueSeatLookupApi venueSeatLookupApi;

    private PerformanceSnapshotService service;

    @BeforeEach
    void setUp() {
        service = new PerformanceSnapshotService(
                performanceRepository,
                venueLookupApi,
                venueSeatLookupApi,
                new PerformanceSaleHeaderReader(showQuerydslRepository, venueLookupApi));
    }

    @Test
    void 공연의_대표_회차_ID를_조회한다() {
        when(performanceRepository.findRepresentativePerformanceIdByShowId(10L)).thenReturn(Optional.of(20L));

        assertThat(service.findRepresentativePerformanceId(10L)).contains(20L);
    }

    @Test
    void 존재하지_않는_회차면_NotFoundException을_던진다() {
        when(showQuerydslRepository.findPerformanceShow(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSaleSnapshot(1L, Set.of(10L))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.getVenueLayout(1L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void venue에_속한_좌석과_회차_grade를_주문_snapshot으로_조합한다() {
        stubPerformanceWithVipGrade();
        when(venueSeatLookupApi.findSeats(3L, Set.of(10L)))
                .thenReturn(List.of(new VenueSeatSnapshot(10L, 1, "가", "A", "1", 0.0, 0.0)));

        final PerformanceSaleSnapshot snapshot = service.getSaleSnapshot(1L, Set.of(10L));

        assertThat(snapshot.seatInfoBySeatId().get(10L).label()).isEqualTo("1F 가구역 A열 1번");
        final PerformanceSaleSnapshot.GradeInfo vip =
                snapshot.gradeInfoByPerformanceGradeId().get(100L);
        assertThat(vip.gradeCode()).isEqualTo("VIP");
        assertThat(vip.gradeName()).isEqualTo("VIP석");
        assertThat(vip.price()).isEqualByComparingTo(new BigDecimal("170000"));
    }

    @Test
    void venue의_좌석_좌표와_회차_grade를_seat_map으로_조합한다() {
        stubPerformanceWithVipGrade();
        when(venueSeatLookupApi.findAllSeatLayouts(3L))
                .thenReturn(List.of(new VenueSeatSnapshot(10L, 1, "가", "A", "1", 129.0, 101.0)));

        final PerformanceLayoutSnapshot layout = service.getVenueLayout(1L);

        assertThat(layout.venueId()).isEqualTo(3L);
        assertThat(layout.venueName()).isEqualTo("공연장");
        assertThat(layout.viewBoxWidth()).isEqualTo(500);
        assertThat(layout.seatLayoutBySeatId().get(10L).x()).isEqualTo(129.0);
        assertThat(layout.gradeLayoutByPerformanceGradeId())
                .containsExactly(Map.entry(100L, new PerformanceLayoutSnapshot.GradeLayout(100L, "VIP", "VIP석", 1)));
    }

    private void stubPerformanceWithVipGrade() {
        when(showQuerydslRepository.findPerformanceShow(1L))
                .thenReturn(Optional.of(new PerformanceShowRow(2L, LocalDateTime.of(2026, 3, 20, 19, 30), "show", 3L)));
        when(venueLookupApi.getVenueSnapshot(3L))
                .thenReturn(new VenueSnapshot(
                        3L, "공연장", null, null, null, null, null, null, new VenueSnapshot.SeatMapLayout(500, 356, 4.8)));
        final PerformanceGrade vip = mock(PerformanceGrade.class);
        when(vip.getId()).thenReturn(100L);
        when(vip.getPrice()).thenReturn(new BigDecimal("170000"));
        when(vip.getSortOrder()).thenReturn(1);
        when(showQuerydslRepository.findPerformanceGrades(1L))
                .thenReturn(List.of(new GradeRow(vip, new Grade("VIP", "VIP석"))));
    }
}
