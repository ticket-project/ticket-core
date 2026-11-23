package com.ticket.show.endpoint;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.ticket.show.usecase.GetShowVenueLayoutUseCase;

@SuppressWarnings("NonAsciiCharacters")
class ShowVenueLayoutControllerContractTest {
    @Test
    void 공연장_레이아웃을_앞단에서_60초_캐시할_수_있게_응답한다() throws Exception {
        final GetShowVenueLayoutUseCase useCase = mock(GetShowVenueLayoutUseCase.class);
        when(useCase.execute(new GetShowVenueLayoutUseCase.Input(1L)))
                .thenReturn(new GetShowVenueLayoutUseCase.Output("올림픽홀", 1200, 800, 12.0));
        final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ShowVenueLayoutController(useCase))
                .build();

        mockMvc.perform(get("/api/v1/shows/1/venue-layout"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.name").value("올림픽홀"))
                .andExpect(jsonPath("$.data.viewBoxWidth").value(1200));
    }
}
