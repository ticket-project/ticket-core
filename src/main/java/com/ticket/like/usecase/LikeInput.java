package com.ticket.like.usecase;

import com.ticket.like.domain.LikeType;
import com.ticket.shared.api.InputChecks;

/** 찜 추가·취소·상태 조회가 함께 받는 입력이다. */
public record LikeInput(Long memberId, LikeType likeType, Long targetId) {
    public LikeInput {
        InputChecks.requirePositiveId(memberId, "memberId");
        InputChecks.requireProvided(likeType, "likeType");
        InputChecks.requirePositiveId(targetId, "targetId");
    }
}
