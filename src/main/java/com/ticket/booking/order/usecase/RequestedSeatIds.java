package com.ticket.booking.order.usecase;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import com.ticket.shared.exception.InvalidRequestException;

/** 주문 요청 좌석 ID 목록이다. 검증한 뒤 오름차순으로 정렬해 담는다. 정렬은 같은 좌석 집합이면 요청 순서와 관계없이 같은 값이 되게 한다. */
public record RequestedSeatIds(List<Long> toList) {
    public RequestedSeatIds {
        if (toList == null) {
            throw new InvalidRequestException("좌석 ID 목록은 null일 수 없습니다.");
        }
        if (toList.stream().anyMatch(Objects::isNull)) {
            throw new InvalidRequestException("null seatId가 포함되어 있습니다.");
        }
        if (toList.size() != new HashSet<>(toList).size()) {
            throw new InvalidRequestException("중복된 seatId가 포함되어 있습니다.");
        }
        toList = toList.stream().sorted().toList();
        if (toList.isEmpty()) {
            throw new InvalidRequestException("선택한 좌석이 없습니다.");
        }
    }

    public int size() {
        return toList.size();
    }
}
