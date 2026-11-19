package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.shared.api.CursorPage;
import com.ticket.show.domain.show.Show;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class GetSaleOpeningSoonShowsUseCaseTest {
    @Mock
    private ShowQuerydslRepository showQuerydslRepository;

    @Mock
    private VenueLookupApi venueLookupApi;

    @InjectMocks
    private GetSaleOpeningSoonShowsUseCase useCase;

    @Test
    void 판매시작임박_공연_목록을_반환한다() {
        LocalDateTime saleStartDate = LocalDateTime.of(2026, 3, 27, 12, 0);
        List<Show> rows = List.of(ShowFixture.show(1L, "concert", 7L, null, null, saleStartDate, 0L, saleStartDate));
        when(showQuerydslRepository.findSaleOpeningSoonPage(
                        new SaleOpeningSoonSearchParam("CONCERT", null, null, null, null, null, null, null),
                        null,
                        5,
                        ShowSort.SALE_START_APPROACHING))
                .thenReturn(new CursorPage<>(rows, false, null));
        when(venueLookupApi.getSummaries(Set.of(7L)))
                .thenReturn(Map.of(
                        7L,
                        ShowFixture.venue(7L, "venue", null)));

        GetSaleOpeningSoonShowsUseCase.Output output =
                useCase.execute(new GetSaleOpeningSoonShowsUseCase.Input("CONCERT", 5));

        assertThat(output.shows())
                .containsExactly(new GetSaleOpeningSoonShowsUseCase.ShowResponse(
                        1L, "concert", "image", "venue", saleStartDate));
    }
}
