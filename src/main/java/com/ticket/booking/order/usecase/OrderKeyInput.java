package com.ticket.booking.order.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import com.ticket.shared.exception.InvalidRequestException;

/** 회원이 자기 주문 하나를 가리키는 입력이다. 주문 상세·상태 조회와 취소가 같이 쓴다. */
public record OrderKeyInput(String orderKey, Long memberId) {
    public OrderKeyInput {
        if (orderKey == null || orderKey.isBlank()) {
            throw new InvalidRequestException("orderKey는 필수입니다.");
        }
        memberId = requirePositiveId(memberId, "memberId");
    }
}
