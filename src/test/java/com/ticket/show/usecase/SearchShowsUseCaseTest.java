package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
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
import com.ticket.venue.api.VenueSnapshot;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class SearchShowsUseCaseTest {
    private static final ShowCursor NEXT_POSITION = new ShowCursor(ShowSort.POPULAR, "DESC", "10", 1L);

    @Mock
    private ShowQuerydslRepository showQuerydslRepository;

    @Mock
    private VenueLookupApi venueLookupApi;

    @InjectMocks
    private SearchShowsUseCase useCase;

    @Test
    void 검색_결과와_커서를_반환한다() {
        ShowSearchCriteria request = new ShowSearchCriteria("concert", null, null, null, null, null, null);
        Show show = ShowFixture.show(
                1L,
                "concert",
                7L,
                LocalDate.of(2026, 3, 27),
                LocalDate.of(2026, 3, 28),
                null,
                10L,
                LocalDateTime.of(2026, 3, 1, 10, 0));
        CursorPage<Show, ShowCursor> result = new CursorPage<>(List.of(show), true, NEXT_POSITION);
        when(showQuerydslRepository.searchShows(request, null, 20, ShowSort.POPULAR))
                .thenReturn(result);
        when(venueLookupApi.getSummaries(Set.of(7L)))
                .thenReturn(Map.of(
                        7L,
                        new VenueSnapshot(
                                7L,
                                "venue",
                                "주소",
                                new VenueSnapshot.RegionView("SEOUL", "서울"),
                                null,
                                null,
                                null,
                                null,
                                new VenueSnapshot.SeatMapLayout(0, 0, 0.0))));

        CursorPage<SearchShowsUseCase.ShowResponse, ShowCursor> output =
                useCase.execute(new SearchShowsUseCase.Input(request, 20, ShowSort.from("popular")));

        assertThat(output.items())
                .containsExactly(new SearchShowsUseCase.ShowResponse(
                        1L,
                        "concert",
                        "image",
                        "venue",
                        LocalDate.of(2026, 3, 27),
                        LocalDate.of(2026, 3, 28),
                        "SEOUL",
                        10L));
        assertThat(output.nextPosition()).isEqualTo(NEXT_POSITION);
        assertThat(output.hasNext()).isTrue();
        verify(showQuerydslRepository).searchShows(request, null, 20, ShowSort.POPULAR);
    }
}
