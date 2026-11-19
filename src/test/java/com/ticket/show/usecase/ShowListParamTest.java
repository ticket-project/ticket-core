package com.ticket.show.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.ticket.venue.api.VenueLookupApi;

@SuppressWarnings("NonAsciiCharacters")
class ShowListParamTest {
    @Test
    void 지역_문자열을_지역_조건으로_그대로_담는다() {
        assertThat(new ShowListParam("MUSICAL", "ROCK", "SEOUL", null).region()).isEqualTo("SEOUL");
    }

    /** 이 변환은 이전에 Spring enum 변환기가 하던 일이고 그 변환기는 공백을 지웠다. 같은 요청이 계속 통해야 한다. */
    @ParameterizedTest
    @ValueSource(strings = {" SEOUL", "SEOUL ", "  SEOUL  "})
    void 앞뒤_공백이_있어도_같은_지역으로_본다(final String region) {
        assertThat(new ShowListParam(null, null, region, null).region()).isEqualTo("SEOUL");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void 지역이_비어있으면_필터하지_않는다(final String region) {
        assertThat(new ShowListParam(null, null, region, null).region()).isNull();
    }

    /** 목록·검색·개수·오픈예정이 이 규칙 하나로 지역을 공연장 집합으로 바꾼다. null(필터 없음)과 빈 집합(그 지역에 공연장 없음)을 구별해야 한다. */
    @Test
    void 지역이_없으면_공연장_조회_없이_null이고_있으면_venue가_준_집합이다() {
        final VenueLookupApi venueLookupApi = mock(VenueLookupApi.class);
        when(venueLookupApi.findIdsByRegion("JEJU")).thenReturn(Set.of());

        assertThat(ShowListParam.venueIdsIn(venueLookupApi, null)).isNull();
        assertThat(ShowListParam.venueIdsIn(venueLookupApi, "JEJU")).isEmpty();
        verify(venueLookupApi, times(1)).findIdsByRegion("JEJU");
    }
}
