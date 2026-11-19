package com.ticket.show.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.show.api.PerformanceSummaryApi;
import com.ticket.show.api.PerformanceSummarySnapshot;
import com.ticket.show.exception.PerformanceNotFoundException;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSnapshot;

import lombok.RequiredArgsConstructor;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class GetPerformanceSummaryUseCase implements PerformanceSummaryApi {
    private final ShowQuerydslRepository showQuerydslRepository;
    private final VenueLookupApi venueLookupApi;

    public record Input(Long performanceId) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
        }
    }

    /** 응답은 공개 계약의 {@link PerformanceSummarySnapshot} 그대로다 — HTTP 응답과 booking이 받는 값이 같다. */
    public PerformanceSummarySnapshot execute(final Input input) {
        final PerformanceShowRow performance = showQuerydslRepository
                .findPerformanceShow(input.performanceId())
                .orElseThrow(() -> new PerformanceNotFoundException(input.performanceId()));

        final VenueSnapshot venue = venueLookupApi.getVenueSnapshot(performance.requireVenueId());
        final String region = venue.region() == null ? null : venue.region().name();

        return new PerformanceSummarySnapshot(performance.title(), region, performance.startTime());
    }

    @Override
    public PerformanceSummarySnapshot getPerformanceSummary(final long performanceId) {
        return execute(new Input(performanceId));
    }
}
