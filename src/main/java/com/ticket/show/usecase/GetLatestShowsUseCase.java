package com.ticket.show.usecase;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.show.domain.show.Show;
import com.ticket.show.persistence.ShowQuerydslRepository;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSnapshot;

import lombok.RequiredArgsConstructor;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class GetLatestShowsUseCase {
    public static final int LATEST_SHOWS_MAX_COUNT = 10;
    private final ShowQuerydslRepository showQuerydslRepository;
    private final VenueLookupApi venueLookupApi;

    public record Input(String category) {}

    public record Output(List<ShowResponse> shows) {}

    public record ShowResponse(
            Long id,
            @Nullable String title,
            @Nullable String image,
            @Nullable LocalDate startDate,
            @Nullable LocalDate endDate,
            @Nullable String venue,
            LocalDateTime createdAt) {}

    public Output execute(final Input input) {
        final List<Show> shows = showQuerydslRepository
                .findAllBySearch(
                        new ShowListParam(input.category(), null, null, null),
                        null,
                        LATEST_SHOWS_MAX_COUNT,
                        ShowSort.LATEST)
                .items();
        final Map<Long, VenueSnapshot> venuesById = venueLookupApi.getSummaries(
                shows.stream().map(Show::getVenueId).collect(Collectors.toSet()));
        return new Output(
                shows.stream().map(show -> toResponse(show, venuesById)).toList());
    }

    private ShowResponse toResponse(final Show show, final Map<Long, VenueSnapshot> venuesById) {
        final VenueSnapshot venue = venuesById.get(show.getVenueId());
        return new ShowResponse(
                show.getId(),
                show.getTitle(),
                ShowCardImagePathConverter.toCardImage(show.getImage()),
                show.getStartDate(),
                show.getEndDate(),
                venue == null ? null : venue.name(),
                show.getCreatedAt());
    }
}
