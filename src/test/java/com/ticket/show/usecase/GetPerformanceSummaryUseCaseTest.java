package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.shared.exception.NotFoundException;
import com.ticket.show.api.PerformanceSummarySnapshot;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSnapshot;

@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class GetPerformanceSummaryUseCaseTest {
    @Mock
    private ShowQuerydslRepository showQuerydslRepository;

    @Mock
    private VenueLookupApi venueLookupApi;

    @InjectMocks
    private GetPerformanceSummaryUseCase useCase;

    @Test
    void 공연_요약정보를_반환한다() {
        LocalDateTime startTime = LocalDateTime.of(2026, 3, 20, 19, 30);
        when(showQuerydslRepository.findPerformanceShow(1L))
                .thenReturn(Optional.of(new PerformanceShowRow(7L, startTime, "싱어게인", 5L)));
        when(venueLookupApi.getVenueSnapshot(5L))
                .thenReturn((new VenueSnapshot(
                        5L,
                        "venue",
                        "주소",
                        new VenueSnapshot.RegionView("CHUNGCHEONG", "충청"),
                        null,
                        null,
                        null,
                        null,
                        new VenueSnapshot.SeatMapLayout(0, 0, 0.0))));

        PerformanceSummarySnapshot output = useCase.execute(new GetPerformanceSummaryUseCase.Input(1L));

        assertThat(output.title()).isEqualTo("싱어게인");
        assertThat(output.region()).isEqualTo("충청");
        assertThat(output.startTime()).isEqualTo(startTime);
    }

    @Test
    void 공연과_연결되지_않은_회차면_예외를_던진다() {
        when(showQuerydslRepository.findPerformanceShow(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(new GetPerformanceSummaryUseCase.Input(1L)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void 지역이_없는_공연장이면_region은_null이다() {
        LocalDateTime startTime = LocalDateTime.of(2026, 3, 20, 19, 30);
        when(showQuerydslRepository.findPerformanceShow(1L))
                .thenReturn(Optional.of(new PerformanceShowRow(7L, startTime, "싱어게인", 5L)));
        when(venueLookupApi.getVenueSnapshot(5L))
                .thenReturn(new VenueSnapshot(
                        5L, "venue", null, null, null, null, null, null, new VenueSnapshot.SeatMapLayout(0, 0, 0.0)));

        PerformanceSummarySnapshot output = useCase.execute(new GetPerformanceSummaryUseCase.Input(1L));

        assertThat(output.region()).isNull();
    }
}
