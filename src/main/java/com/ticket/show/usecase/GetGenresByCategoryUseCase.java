package com.ticket.show.usecase;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.show.domain.Genre;
import com.ticket.show.domain.GenreRepository;

import lombok.RequiredArgsConstructor;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class GetGenresByCategoryUseCase {
    private final GenreRepository genreRepository;

    public record GenreResponse(
            Long id, String code, @Nullable String name) {}

    /** 카테고리 코드가 없거나 공백이면 전체 장르다. */
    public List<GenreResponse> execute(final @Nullable String categoryCode) {
        final List<Genre> genres = categoryCode == null || categoryCode.isBlank()
                ? genreRepository.findAllByOrderByCategoryIdAscNameAsc()
                : genreRepository.findAllByCategoryCodeOrderByName(categoryCode);
        return genres.stream()
                .map(genre -> new GenreResponse(genre.getId(), genre.getCode(), genre.getName()))
                .toList();
    }
}
