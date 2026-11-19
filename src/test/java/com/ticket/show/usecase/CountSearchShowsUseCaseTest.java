package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class CountSearchShowsUseCaseTest {
    @Mock
    private ShowQuerydslRepository showQuerydslRepository;

    @Mock
    private VenueLookupApi venueLookupApi;

    @InjectMocks
    private CountSearchShowsUseCase useCase;

    @Test
    void 검색_개수를_응답으로_감싼다() {
        ShowSearchCriteria request = new ShowSearchCriteria("뮤지컬", null, null, null, null, null, null);
        when(showQuerydslRepository.countSearchShows(request, null)).thenReturn(42L);

        CountSearchShowsUseCase.Output output = useCase.execute(new CountSearchShowsUseCase.Input(request));

        assertThat(output.count()).isEqualTo(42L);
        verify(showQuerydslRepository).countSearchShows(request, null);
    }
}
