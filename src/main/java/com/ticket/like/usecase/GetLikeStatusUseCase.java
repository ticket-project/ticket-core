package com.ticket.like.usecase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.like.domain.LikeRepository;

import lombok.RequiredArgsConstructor;

/** 대상 존재·요청 회원의 활성 상태를 확인하지 않는다(like package-info). */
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
