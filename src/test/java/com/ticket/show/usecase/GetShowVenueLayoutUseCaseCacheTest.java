package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import com.ticket.shared.config.CacheConfig;
import com.ticket.show.domain.show.ShowRepository;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSnapshot;

/** 예매 화면에 들어오는 사용자마다 DB 두 번을 읽던 venue-layout을 공연별로 한 번만 읽는지 본다. */
@SuppressWarnings("NonAsciiCharacters")
@SpringJUnitConfig({CacheConfig.class, GetShowVenueLayoutUseCase.class})
class GetShowVenueLayoutUseCaseCacheTest {
    @MockitoBean
    private ShowRepository showRepository;

    @MockitoBean
    private VenueLookupApi venueLookupApi;

    @Autowired
    private GetShowVenueLayoutUseCase useCase;

    @Test
    void 같은_공연은_한_번만_읽고_다른_공연은_따로_읽는다() {
        when(showRepository.findById(1L)).thenReturn(Optional.of(ShowFixture.show(1L, "공연1", 200L)));
        when(showRepository.findById(2L)).thenReturn(Optional.of(ShowFixture.show(2L, "공연2", 200L)));
        when(venueLookupApi.getVenueSnapshot(200L))
                .thenReturn(new VenueSnapshot(
                        200L,
                        "올림픽홀",
                        null,
                        null,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        null,
                        null,
                        new VenueSnapshot.SeatMapLayout(1000, 800, 12.0)));

        assertThat(useCase.execute(new GetShowVenueLayoutUseCase.Input(1L)))
                .isEqualTo(new GetShowVenueLayoutUseCase.Output("올림픽홀", 1000, 800, 12.0));
        useCase.execute(new GetShowVenueLayoutUseCase.Input(1L));
        useCase.execute(new GetShowVenueLayoutUseCase.Input(2L));

        verify(showRepository, times(1)).findById(1L);
        verify(showRepository, times(1)).findById(2L);
    }
}
