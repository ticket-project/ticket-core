package com.ticket.show.endpoint;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ticket.shared.web.ApiResponse;
import com.ticket.show.usecase.GetGenresByCategoryUseCase;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/genres")
@RequiredArgsConstructor
@Tag(name = "장르(Genre)", description = "장르 관련 API")
public class GenreController {
    private final GetGenresByCategoryUseCase getGenresByCategoryUseCase;

    @Operation(summary = "장르 목록 조회", description = "카테고리별 장르 목록을 조회합니다. 카테고리 코드를 지정하지 않으면 전체 장르를 조회합니다.")
    @GetMapping
    public ApiResponse<List<GetGenresByCategoryUseCase.GenreResponse>> getGenres(
            @Parameter(description = "카테고리 코드 (예: CONCERT, THEATER, MUSICAL)", example = "CONCERT")
                    @RequestParam(required = false)
                    final String category) {
        return ApiResponse.success(getGenresByCategoryUseCase.execute(category));
    }
}
