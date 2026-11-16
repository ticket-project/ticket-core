package com.ticket.like.usecase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.like.domain.LikeRepository;

import lombok.RequiredArgsConstructor;

/** 대상 존재 확인은 하지 않는다 — {@link AddLikeUseCase}의 설명과 같은 이유다. 요청 회원의 활성 상태도 확인하지 않는다(인증은 토큰만 본다, like package-info 참고). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class GetLikeStatusUseCase {
    private final LikeRepository likeRepository;

    public LikeStatus execute(final LikeInput input) {

        final boolean liked = likeRepository.existsByMemberIdAndLikeTypeAndTargetId(
                input.memberId(), input.likeType(), input.targetId());
        final long likeCount = likeRepository.countByLikeTypeAndTargetId(input.likeType(), input.targetId());
        return new LikeStatus(input.targetId(), liked, likeCount);
    }
}
