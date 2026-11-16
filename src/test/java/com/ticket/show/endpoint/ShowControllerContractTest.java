package com.ticket.show.endpoint;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.ticket.member.api.AuthenticatedMember;
import com.ticket.member.exception.handler.MemberExceptionHandler;
import com.ticket.security.exception.handler.SecurityExceptionHandler;
import com.ticket.security.http.AuthenticatedMemberArgumentResolver;
import com.ticket.shared.api.CursorPage;
import com.ticket.shared.exception.handler.GlobalExceptionHandler;
import com.ticket.show.domain.show.SaleDisplayStatus;
import com.ticket.show.domain.show.SaleType;
import com.ticket.show.endpoint.cursor.ShowCursorCodec;
import com.ticket.show.exception.handler.ShowExceptionHandler;
import com.ticket.show.usecase.CountSearchShowsUseCase;
import com.ticket.show.usecase.GetLatestShowsUseCase;
import com.ticket.show.usecase.GetMyShowLikesUseCase;
import com.ticket.show.usecase.GetSaleOpeningSoonShowsPageUseCase;
import com.ticket.show.usecase.GetSaleOpeningSoonShowsUseCase;
import com.ticket.show.usecase.GetShowDetailUseCase;
import com.ticket.show.usecase.GetShowDetailUseCase.PriceSummaryResponse;
import com.ticket.show.usecase.GetShowsUseCase;
import com.ticket.show.usecase.SearchShowsUseCase;
import com.ticket.show.usecase.ShowCursor;
import com.ticket.show.usecase.ShowSort;

import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NonAsciiCharacters")
class ShowControllerContractTest {
    private static final ShowCursor NEXT_POSITION = new ShowCursor(ShowSort.POPULAR, "DESC", "10", 1L);

    /** 기존 wire 포맷을 유지한다: URL-safe Base64(JSON(ShowCursor)). */
    private static final String EXPECTED_NEXT_CURSOR = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(JsonMapper.builder()
                    .build()
                    .writeValueAsString(NEXT_POSITION)
                    .getBytes(StandardCharsets.UTF_8));

    @Test
    void 찜_커서는_십진수_문자열로_주고받고_인증된_회원_id를_사용한다() throws Exception {
        GetMyShowLikesUseCase likes = mock(GetMyShowLikesUseCase.class);
        when(likes.execute(any())).thenReturn(new CursorPage<>(List.of(), false, 9L));
        MockMvc mockMvc = likesMockMvc(likes);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        new AuthenticatedMember(1L, "MEMBER"), null, List.of()));
        try {
            mockMvc.perform(get("/api/v1/members/me/likes")
                            .param("memberId", "2")
                            .param("cursor", "9"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.nextCursor").value("9"));
        } finally {
            SecurityContextHolder.clearContext();
        }

        ArgumentCaptor<GetMyShowLikesUseCase.Input> captor = ArgumentCaptor.forClass(GetMyShowLikesUseCase.Input.class);
        verify(likes).execute(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().memberId()).isEqualTo(1L);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().cursorLikeId())
                .isEqualTo(9L);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().size()).isEqualTo(20);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void 찜_커서가_비어있으면_첫_페이지로_본다(final String cursor) throws Exception {
        GetMyShowLikesUseCase likes = mock(GetMyShowLikesUseCase.class);
        when(likes.execute(any())).thenReturn(new CursorPage<>(List.of(), false, null));
        MockMvc mockMvc = likesMockMvc(likes);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        new AuthenticatedMember(1L, "MEMBER"), null, List.of()));
        try {
            mockMvc.perform(get("/api/v1/members/me/likes").param("cursor", cursor))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        } finally {
            SecurityContextHolder.clearContext();
        }
        ArgumentCaptor<GetMyShowLikesUseCase.Input> captor = ArgumentCaptor.forClass(GetMyShowLikesUseCase.Input.class);
        verify(likes).execute(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().cursorLikeId())
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "9999999999999999999999"})
    void 찜_커서가_숫자가_아니면_400을_반환한다(final String cursor) throws Exception {
        GetMyShowLikesUseCase likes = mock(GetMyShowLikesUseCase.class);
        MockMvc mockMvc = likesMockMvc(likes);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        new AuthenticatedMember(1L, "MEMBER"), null, List.of()));
        try {
            mockMvc.perform(get("/api/v1/members/me/likes").param("cursor", cursor))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("E400"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(likes);
    }

    @Test
    void 찜_목록_size가_양수가_아니면_400을_반환한다() throws Exception {
        GetMyShowLikesUseCase likes = mock(GetMyShowLikesUseCase.class);
        MockMvc mockMvc = likesMockMvc(likes);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        new AuthenticatedMember(1L, "MEMBER"), null, List.of()));
        try {
            mockMvc.perform(get("/api/v1/members/me/likes").param("size", "0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("E400"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(likes);
    }

    @Test
    void 찜_목록은_인증_정보가_없으면_401을_반환한다() throws Exception {
        GetMyShowLikesUseCase likes = mock(GetMyShowLikesUseCase.class);
        SecurityContextHolder.clearContext();
        likesMockMvc(likes).perform(get("/api/v1/members/me/likes")).andExpect(status().isUnauthorized());
        verifyNoInteractions(likes);
    }

    private MockMvc likesMockMvc(final GetMyShowLikesUseCase likes) {
        ShowController controller = new ShowController(
                mock(GetShowsUseCase.class),
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                mock(SearchShowsUseCase.class),
                mock(CountSearchShowsUseCase.class),
                mock(GetShowDetailUseCase.class),
                likes,
                new ShowCursorCodec(JsonMapper.builder().build()));
        return MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticatedMemberArgumentResolver())
                .setControllerAdvice(
                        new GlobalExceptionHandler(),
                        new ShowExceptionHandler(),
                        new MemberExceptionHandler(),
                        new SecurityExceptionHandler())
                .build();
    }

    @Test
    void 공연_목록_api는_슬라이스_응답_계약을_유지한다() throws Exception {
        GetShowsUseCase getShowsUseCase = mock(GetShowsUseCase.class);
        ShowController controller = new ShowController(
                getShowsUseCase,
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                mock(SearchShowsUseCase.class),
                mock(CountSearchShowsUseCase.class),
                mock(GetShowDetailUseCase.class),
                mock(GetMyShowLikesUseCase.class),
                new ShowCursorCodec(JsonMapper.builder().build()));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        GetShowsUseCase.ShowResponse show = new GetShowsUseCase.ShowResponse(
                1L,
                "공연",
                "부제",
                "image",
                List.of("장르"),
                LocalDate.of(2026, 3, 20),
                LocalDate.of(2026, 3, 21),
                10L,
                SaleType.GENERAL,
                LocalDateTime.of(2026, 3, 19, 10, 0),
                LocalDateTime.of(2026, 3, 21, 10, 0),
                LocalDateTime.of(2026, 3, 18, 10, 0),
                "SEOUL",
                "장소");
        when(getShowsUseCase.execute(any(GetShowsUseCase.Input.class)))
                .thenReturn(new CursorPage<>(List.of(show), true, NEXT_POSITION));

        mockMvc.perform(get("/api/v1/shows").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].id").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andExpect(jsonPath("$.data.size").value(5))
                .andExpect(jsonPath("$.data.numberOfElements").value(1))
                .andExpect(jsonPath("$.data.nextCursor").value(EXPECTED_NEXT_CURSOR))
                .andExpect(jsonPath("$.error").isEmpty());
    }

    @Test
    void 공연_검색_api는_슬라이스_응답_계약을_유지한다() throws Exception {
        SearchShowsUseCase searchShowsUseCase = mock(SearchShowsUseCase.class);
        ShowController controller = new ShowController(
                mock(GetShowsUseCase.class),
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                searchShowsUseCase,
                mock(CountSearchShowsUseCase.class),
                mock(GetShowDetailUseCase.class),
                mock(GetMyShowLikesUseCase.class),
                new ShowCursorCodec(JsonMapper.builder().build()));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        SearchShowsUseCase.ShowResponse item = new SearchShowsUseCase.ShowResponse(
                1L, "공연", "image", "장소", LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 21), "SEOUL", 10L);
        when(searchShowsUseCase.execute(any(SearchShowsUseCase.Input.class)))
                .thenReturn(new CursorPage<>(List.of(item), true, NEXT_POSITION));

        mockMvc.perform(get("/api/v1/shows/search").param("keyword", "공연"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].id").value(1))
                .andExpect(jsonPath("$.data.nextCursor").value(EXPECTED_NEXT_CURSOR))
                .andExpect(jsonPath("$.error").isEmpty());
    }

    @Test
    void 나머지_공연_조회_경로도_기존_유스케이스에_연결된다() throws Exception {
        GetLatestShowsUseCase latest = mock(GetLatestShowsUseCase.class);
        GetSaleOpeningSoonShowsUseCase soon = mock(GetSaleOpeningSoonShowsUseCase.class);
        GetSaleOpeningSoonShowsPageUseCase soonPage = mock(GetSaleOpeningSoonShowsPageUseCase.class);
        CountSearchShowsUseCase count = mock(CountSearchShowsUseCase.class);
        when(latest.execute(any())).thenReturn(new GetLatestShowsUseCase.Output(List.of()));
        when(soon.execute(any())).thenReturn(new GetSaleOpeningSoonShowsUseCase.Output(List.of()));
        when(soonPage.execute(any())).thenReturn(new CursorPage<>(List.of(), false, null));
        when(count.execute(any())).thenReturn(new CountSearchShowsUseCase.Output(0));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ShowController(
                        mock(GetShowsUseCase.class),
                        latest,
                        soon,
                        soonPage,
                        mock(SearchShowsUseCase.class),
                        count,
                        mock(GetShowDetailUseCase.class),
                        mock(GetMyShowLikesUseCase.class),
                        new ShowCursorCodec(JsonMapper.builder().build())))
                .build();

        mockMvc.perform(get("/api/v1/shows/latest")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/shows/sale-opening-soon")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/shows/sale-opening-soon/page")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/shows/search/count")).andExpect(status().isOk());
        verify(latest).execute(any());
        verify(soon).execute(any());
        verify(soonPage).execute(any());
        verify(count).execute(any());
    }

    @Test
    void show_detail_response의_회차는_일정만_담고_예매_정책_필드를_노출하지_않는다() throws Exception {
        GetShowDetailUseCase getShowDetailUseCase = mock(GetShowDetailUseCase.class);
        ShowController controller = new ShowController(
                mock(GetShowsUseCase.class),
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                mock(SearchShowsUseCase.class),
                mock(CountSearchShowsUseCase.class),
                getShowDetailUseCase,
                mock(GetMyShowLikesUseCase.class),
                new ShowCursorCodec(JsonMapper.builder().build()));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        GetShowDetailUseCase.PerformanceResponse performance = new GetShowDetailUseCase.PerformanceResponse(
                10L, 1L, LocalDateTime.of(2026, 3, 20, 19, 0), LocalDateTime.of(2026, 3, 20, 21, 0));
        GetShowDetailUseCase.Output detail = new GetShowDetailUseCase.Output(
                1L,
                "공연",
                "부제",
                "소개",
                LocalDate.of(2026, 3, 20),
                LocalDate.of(2026, 3, 21),
                120,
                10L,
                2L,
                SaleDisplayStatus.ON_SALE,
                SaleType.GENERAL,
                LocalDateTime.of(2026, 3, 10, 10, 0),
                LocalDateTime.of(2026, 3, 20, 20, 0),
                "image",
                null,
                null,
                List.of("콘서트"),
                List.of(new GetShowDetailUseCase.GradeResponse(1L, "VIP석", java.math.BigDecimal.valueOf(170000))),
                new PriceSummaryResponse(java.math.BigDecimal.valueOf(100000), java.math.BigDecimal.valueOf(200000)),
                List.of(new GetShowDetailUseCase.PerformanceDateResponse(
                        LocalDate.of(2026, 3, 20), List.of(performance))));

        when(getShowDetailUseCase.execute(new GetShowDetailUseCase.Input(1L))).thenReturn(detail);

        mockMvc.perform(get("/api/v1/shows/1"))
                .andExpect(status().isOk())
                // ADR 0007: 내부 컴포넌트 이름은 display 어휘로 바꼈지만 공개 JSON 이름은 그대로다.
                .andExpect(jsonPath("$.data.bookingStatus").value("ON_SALE"))
                .andExpect(jsonPath("$.data.saleType").value("GENERAL"))
                .andExpect(jsonPath("$.data.saleStartDate").exists())
                .andExpect(jsonPath("$.data.saleEndDate").exists())
                .andExpect(jsonPath("$.data.saleDisplayStatus").doesNotExist())
                .andExpect(jsonPath("$.data.displaySaleType").doesNotExist())
                .andExpect(jsonPath("$.data.grades[0].id").value(1))
                .andExpect(jsonPath("$.data.grades[0].gradeName").value("VIP석"))
                .andExpect(jsonPath("$.data.grades[0].price").value(170000))
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].id")
                        .value(10))
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].performanceNo")
                        .value(1))
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].orderOpenTime")
                        .doesNotExist())
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].orderCloseTime")
                        .doesNotExist())
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].entryType")
                        .doesNotExist())
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].queueRequired")
                        .doesNotExist())
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].redirectUrl")
                        .doesNotExist())
                .andExpect(jsonPath("$.data.performanceDates[0].performances[0].queueEnterUrl")
                        .doesNotExist());
    }

    @Test
    void showId가_양수가_아니면_400_계약을_지킨다() throws Exception {
        GetShowDetailUseCase getShowDetailUseCase = mock(GetShowDetailUseCase.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(newController(getShowDetailUseCase))
                .setControllerAdvice(new GlobalExceptionHandler(), new ShowExceptionHandler())
                .build();

        mockMvc.perform(get("/api/v1/shows/-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.result").value("ERROR"))
                .andExpect(jsonPath("$.error.code").value("E400"));

        verifyNoInteractions(getShowDetailUseCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "101"})
    void size가_1부터_100_밖이면_400_계약을_지킨다(final String size) throws Exception {
        GetShowsUseCase getShowsUseCase = mock(GetShowsUseCase.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(newControllerWithShows(getShowsUseCase))
                .setControllerAdvice(new GlobalExceptionHandler(), new ShowExceptionHandler())
                .build();

        mockMvc.perform(get("/api/v1/shows").param("size", size))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.result").value("ERROR"))
                .andExpect(jsonPath("$.error.code").value("E400"));

        verifyNoInteractions(getShowsUseCase);
    }

    private ShowController newController(final GetShowDetailUseCase getShowDetailUseCase) {
        return new ShowController(
                mock(GetShowsUseCase.class),
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                mock(SearchShowsUseCase.class),
                mock(CountSearchShowsUseCase.class),
                getShowDetailUseCase,
                mock(GetMyShowLikesUseCase.class),
                new ShowCursorCodec(JsonMapper.builder().build()));
    }

    private ShowController newControllerWithShows(final GetShowsUseCase getShowsUseCase) {
        return new ShowController(
                getShowsUseCase,
                mock(GetLatestShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsUseCase.class),
                mock(GetSaleOpeningSoonShowsPageUseCase.class),
                mock(SearchShowsUseCase.class),
                mock(CountSearchShowsUseCase.class),
                mock(GetShowDetailUseCase.class),
                mock(GetMyShowLikesUseCase.class),
                new ShowCursorCodec(JsonMapper.builder().build()));
    }
}
