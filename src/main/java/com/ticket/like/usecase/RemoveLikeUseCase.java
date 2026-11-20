package com.ticket.like.usecase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.like.domain.LikeRepository;
import com.ticket.like.domain.LikeType;

import lombok.RequiredArgsConstructor;

/**
 * 대상 존재·요청 회원의 활성 상태를 확인하지 않는다(like package-info).
 *
 * <p>찜하지 않은 상태로 불러도 예외 없이 현재 상태(liked=false)를 돌려준다(멱등).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class RemoveLikeUseCase {
    private final LikeRepository likeRepository;

    public LikeStatus execute(final LikeInput input) {
        final Long memberId = input.memberId();
        final LikeType likeType = input.likeType();
        final Long targetId = input.targetId();

        likeRepository
                .findByMemberIdAndLikeTypeAndTargetId(memberId, likeType, targetId)
                .ifPresent(likeRepository::delete);

        return new LikeStatus(targetId, false, likeRepository.countByLikeTypeAndTargetId(likeType, targetId));
    }
}
