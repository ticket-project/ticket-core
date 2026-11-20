package com.ticket.booking.order.usecase;

import java.time.LocalDateTime;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.member.api.MemberLookupApi;

import lombok.RequiredArgsConstructor;

/**
 * 예매를 시작해도 되는지 확인한다. 정상 주문은 {@link #check}만 부르고 DB를 읽지 않는다. 회원과 좌석은 주문 쓰기 트랜잭션이 확인한다({@link PendingOrderCreator}의 회원
 * 확인과 좌석 임대, 2026-11-20 D6).
 *
 * <p>{@link #requireBookable}은 주문 생성이 실패했을 때만 부른다. 예전에는 Redis 선점 전에 회원·좌석을 먼저 읽었으므로, 실패한 요청은 탈퇴 회원(E404)·이 회차 좌석이
 * 아님(E4000)·판매 불가 좌석(E3003)을 다른 오류보다 먼저 받았다. 그 오류 코드와 순서를 지키려고 실패한 요청에서만 같은 확인을 다시 한다.
 */
@Component
@RequiredArgsConstructor
public class BookingPreflightReader {
    private final BookingEntryGuard bookingEntryGuard;
    private final MemberLookupApi memberLookupApi;
    private final PerformanceSeatRepository performanceSeatRepository;

    /**
     * 지금 이 회차의 예매를 받을 수 있는지 본다 — 판매 정책(회차별 1초 캐시)·예매 기간·입장권과 선점 좌석 수 한도. 트랜잭션을 열지 않는다. 캐시가 비었을 때만 정책을 읽고, 그 조회는 저장소가 짧게
     * 연다.
     */
    public PerformanceSalesPolicy check(
            final Long memberId,
            final Long performanceId,
            final RequestedSeatIds requestedSeatIds,
            final @Nullable String admissionToken,
            final LocalDateTime now) {
        final PerformanceSalesPolicy policy = bookingEntryGuard.check(performanceId, memberId, admissionToken, now);
        policy.ensureWithinHoldLimit(requestedSeatIds.size());
        return policy;
    }

    /**
     * 주문 생성이 실패한 요청에서만 부른다. 탈퇴 회원이면 E404, 이 회차 좌석이 아니면 E4000, 판매 불가 좌석이면 E3003을 던진다. 모두 통과하면 아무것도 던지지 않는다 — 호출자가 자기 실패
     * 오류(E6000 등)로 답한다. 두 조회를 connection 한 번으로 끝내려고 읽기 트랜잭션 하나로 묶는다.
     */
    @Transactional(readOnly = true)
    public void requireBookable(
            final Long memberId, final Long performanceId, final RequestedSeatIds requestedSeatIds) {
        memberLookupApi.requireActive(memberId);

        final List<PerformanceSeat> performanceSeats =
                performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(performanceId, requestedSeatIds.toList());
        if (performanceSeats.size() != requestedSeatIds.size()) {
            throw new BookingException(BookingErrorCode.E4000);
        }
        final boolean hasUnavailableSeat =
                performanceSeats.stream().anyMatch(seat -> seat.getState() != PerformanceSeatState.AVAILABLE);
        if (hasUnavailableSeat) {
            throw new BookingException(BookingErrorCode.E3003);
        }
    }
}
