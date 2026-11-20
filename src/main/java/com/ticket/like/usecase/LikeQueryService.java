package com.ticket.like.usecase;

import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.like.api.LikeQueryApi;
import com.ticket.like.api.LikeSnapshot;
import com.ticket.like.domain.Like;
import com.ticket.like.domain.LikeRepository;
import com.ticket.like.domain.LikeType;
import com.ticket.shared.api.CursorPage;

import lombok.RequiredArgsConstructor;

/** {@link LikeQueryApi}의 like 소유 구현이다. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LikeQueryService implements LikeQueryApi {
    private final LikeRepository likeRepository;

    @Override
    public long countByTarget(final String targetType, final long targetId) {
        return likeRepository.countByLikeTypeAndTargetId(LikeType.from(targetType), targetId);
    }

    @Override
    public CursorPage<LikeSnapshot, Long> findLiked(
            final String targetType, final long memberId, final @Nullable Long cursorLikeId, final int size) {
        // size가 1 미만이면 PageRequest.ofSize가 저장소를 부르기 전에 IllegalArgumentException("Page size must not be
        // less than one")으로 끊는다.
        final Slice<Like> page = likeRepository.findByMemberIdAndLikeTypeAndIdLessThanOrderByIdDesc(
                memberId,
                LikeType.from(targetType),
                cursorLikeId == null ? Long.MAX_VALUE : cursorLikeId,
                PageRequest.ofSize(size));
        final @Nullable Long nextPosition =
                page.hasNext() ? page.getContent().getLast().getId() : null;
        return new CursorPage<>(
                page.getContent().stream().map(LikeQueryService::toSnapshot).toList(), page.hasNext(), nextPosition);
    }

    private static LikeSnapshot toSnapshot(final Like like) {
        return new LikeSnapshot(like.getId(), like.getTargetId(), like.getCreatedAt());
    }
}
