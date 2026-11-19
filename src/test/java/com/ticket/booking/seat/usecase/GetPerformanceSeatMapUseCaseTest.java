package com.ticket.booking.seat.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.show.api.PerformanceLayoutApi;
import com.ticket.show.api.PerformanceLayoutSnapshot;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class GetPerformanceSeatMapUseCaseTest {
    @Mock
    private PerformanceLayoutApi performanceLayoutApi;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @InjectMocks
    private GetPerformanceSeatMapUseCase useCase;

    @Test
    void 편성된_좌석만_venue_배치와_등급을_조합해_반환한다() {
        // given
        PerformanceLayoutSnapshot layout = new PerformanceLayoutSnapshot(
                10L,
                3L,
                "예술의전당",
                500,
                356,
                4.8,
                Map.of(
                        101L,
                        new PerformanceLayoutSnapshot.SeatLayout(101L, 1, "가", "A", "1", 129.0, 101.0),
                        102L,
                        new PerformanceLayoutSnapshot.SeatLayout(102L, 1, "가", "A", "2", 140.0, 101.0)),
                Map.of(31L, new PerformanceLayoutSnapshot.GradeLayout(31L, "VIP", "VIP석", 1)));
        // seat 102는 이 회차에 판매 편성(PerformanceSeat)되지 않아 응답에서 제외돼야 한다.
        List<PerformanceSeat> rows = List.of(PerformanceSeatFixture.seat(501L, 101L, 31L, BigDecimal.valueOf(170000)));

        when(performanceLayoutApi.getVenueLayout(10L)).thenReturn(layout);
        when(performanceSeatRepository.findAllByPerformanceId(10L)).thenReturn(rows);
        // when
        GetPerformanceSeatMapUseCase.Output output = useCase.execute(new GetPerformanceSeatMapUseCase.Input(10L));
        // then
        assertThat(output.venue().venueId()).isEqualTo(3L);
        assertThat(output.seats()).hasSize(1);
        GetPerformanceSeatMapUseCase.SeatResponse entry = output.seats().get(0);
        assertThat(entry.performanceSeatId()).isEqualTo(501L);
        assertThat(entry.seatId()).isEqualTo(101L);
        assertThat(entry.performanceGradeId()).isEqualTo(31L);
        assertThat(entry.gradeCode()).isEqualTo("VIP");
        assertThat(entry.price()).isEqualByComparingTo(BigDecimal.valueOf(170000));
        // 좌석 수와 무관하게 show와 booking 조회는 각각 한 번이다.
        verify(performanceLayoutApi, times(1)).getVenueLayout(10L);
        verify(performanceSeatRepository, times(1)).findAllByPerformanceId(10L);
    }

}
