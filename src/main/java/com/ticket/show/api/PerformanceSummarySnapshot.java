package com.ticket.show.api;

import java.time.LocalDateTime;

import org.jspecify.annotations.Nullable;

/**
 * 회차 요약이다. {@code GET /api/v1/performances/{performanceId}/summary} 응답과 같은 값이다.
 *
 * <p>{@code region}은 지역 표시명({@code "서울"})이다. 공연 목록 응답의 {@code region}은 지역 코드({@code "SEOUL"})라 다르다.
 */
public record PerformanceSummarySnapshot(
        @Nullable String title,
        @Nullable String region,
        @Nullable LocalDateTime startTime) {}
