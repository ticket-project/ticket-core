package com.ticket.show.endpoint;

import java.time.Duration;

import jakarta.validation.constraints.Positive;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ticket.shared.web.ApiResponse;
import com.ticket.show.usecase.GetShowVenueLayoutUseCase;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * {@code /api/v1/shows/{showId}/venue-layout}은 물리적 좌석 배치(Venue layout)만 다룬다.
 *
 * <p>{@code /api/v1/shows/{showId}/seats}는 기존 프론트 호환을 위해 booking이 대표 회차의 좌석·가격으로 제공한다. 회차 기준 seat-map API는 booking의
 * {@code PerformanceSeatQueryController}가 제공한다.
 */
@RestController
@RequestMapping("/api/v1/shows")
@RequiredArgsConstructor
@Tag(name = "공연(Show)", description = "공연 정보·공연장 레이아웃 조회 API")
public class ShowVenueLayoutController {
    /**
     * 공연마다 같은 공개 응답이라 앞단 CDN(CloudFront)과 브라우저가 60초 동안 대신 응답한다(docs/plans/cdn-public-gets.md). 이 헤더가 있으면 Spring
     * Security가 {@code no-store}를 붙이지 않는다.
     */
    private static final CacheControl SHARED_CACHE =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic();

    private final GetShowVenueLayoutUseCase getShowVenueLayoutUseCase;

    @Operation(summary = "공연장 레이아웃 조회", description = """
            공연 ID로 해당 공연장의 레이아웃(공연장 이름, SVG viewBox 크기, 좌석 지름)을 조회합니다.
            공연별로 최대 약 11분 전 값일 수 있습니다(서버 10분, 앞단·브라우저 캐시 60초).
            """)
    @GetMapping("/{showId}/venue-layout")
    public ResponseEntity<ApiResponse<GetShowVenueLayoutUseCase.Output>> getVenueLayout(
            @Parameter(description = "공연 ID", example = "1") @PathVariable @Positive final Long showId) {
        return ResponseEntity.ok()
                .cacheControl(SHARED_CACHE)
                .body(ApiResponse.success(
                        getShowVenueLayoutUseCase.execute(new GetShowVenueLayoutUseCase.Input(showId))));
    }
}
