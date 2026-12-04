package com.ticket.booking.order.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.order.usecase.PendingOrderCreator.CreatedOrder;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 선택한 좌석으로 결제를 기다리는 PENDING 주문을 만든다(ADR 0024).
 *
 * <ol>
 *   <li>입장 확인 — 판매 정책(캐시)·예매 기간·입장권·1인 좌석 수
 *   <li>본인 선택 확인 — 요청 좌석이 모두 이 회원이 지금 선택 중인 좌석인가(ADR 0021). Redis를 한 번 읽는다
 *   <li>주문 저장 — {@link PendingOrderCreator}의 트랜잭션 하나. 좌석 판정은 여기 DB 선점 한 곳이 한다(ADR 0023)
 *   <li>커밋 뒤 표시 — Redis에 선점 표시·본인 선택 정리·HELD 발행을 한 번 쓴다. 실패해도 주문은 성공이다(ADR 0026)
 * </ol>
 *
 * <p>Redis는 DB보다 먼저 바꾸지 않는다. 그래서 주문 저장이 실패해도 되돌릴 것이 없다. 선택 확인과 DB 선점 사이 몇 ms 동안 선택이 만료되고 남이 다시 고르면 먼저 DB에 닿은 주문이 좌석을
 * 가진다 — 중복 판매는 DB 선점이 막는다.
 *
 * <p>이 클래스는 DB 트랜잭션을 열지 않는다. 열면 Redis 왕복이 그 안에 들어가 connection을 오래 쥔다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreateOrderUseCase {
    private final BookingEntryGuard bookingEntryGuard;
    private final SeatSelectionStore seatSelectionStore;
    private final OrderRepository orderRepository;
    private final PendingOrderCreator pendingOrderCreator;
    private final HoldStore holdStore;
    private final TimeOrderedKeys timeOrderedKeys;
    private final Clock clock;

    /** seatIds의 null·빈 목록·중복은 도메인 불변식이라 {@link RequestedSeatIds}가 판정한다. 여기서 다시 검사하지 않는다. */
    public record Input(
            Long performanceId,
            List<Long> seatIds,
            Long memberId,
            @Nullable String admissionToken) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
            memberId = requirePositiveId(memberId, "memberId");
        }
    }

    public record Output(String orderKey, OrderState status, LocalDateTime expiresAt, long remainingSeconds) {}

    public Output execute(final Input input) {
        final List<Long> seatIds = new RequestedSeatIds(input.seatIds()).toList();
        final LocalDateTime now = LocalDateTime.now(clock);

        final PerformanceSalesPolicy policy =
                bookingEntryGuard.check(input.performanceId(), input.memberId(), input.admissionToken(), now);
        policy.ensureWithinHoldLimit(seatIds.size());

        requireOwnSelection(input.memberId(), input.performanceId(), seatIds);

        final Hold hold = new Hold(
                timeOrderedKeys.next("HOLD-"),
                input.memberId(),
                input.performanceId(),
                seatIds,
                now.plus(policy.holdDuration()));
        final CreatedOrder created = create(hold);

        markHeld(hold, created);
        return new Output(
                created.orderKey(),
                OrderState.PENDING,
                hold.expiresAt(),
                Duration.between(LocalDateTime.now(clock), hold.expiresAt()).getSeconds());
    }

    /**
     * 요청 좌석이 모두 이 회원의 선택이어야 한다(ADR 0021). 빠진 좌석이 있으면 같은 회원·회차의 PENDING 주문이 있는지 먼저 본다 — 앞 주문이 커밋 뒤 선택을 정리한 더블클릭이라 진행 중
     * 주문 오류다. 아니면 빠진 좌석이 모두 최근에 선택 시간이 지나 풀린 것일 때 E4007, 그 밖은 E4006이다(남의 선택 여부는 알리지 않는다).
     */
    private void requireOwnSelection(final Long memberId, final Long performanceId, final List<Long> seatIds) {
        final String memberKey = memberId.toString();
        final Set<Long> selected = seatSelectionStore.getSelectedSeatIdsByMember(performanceId, memberKey);
        final List<Long> missing =
                seatIds.stream().filter(seatId -> !selected.contains(seatId)).toList();
        if (missing.isEmpty()) {
            return;
        }
        if (orderRepository.existsByMemberIdAndPerformanceIdAndStatus(memberId, performanceId, OrderState.PENDING)) {
            throw new BookingException(BookingErrorCode.E5004);
        }
        final boolean allRecentlyExpired = seatSelectionStore
                .getRecentlyExpiredSeatIdsByMember(performanceId, memberKey)
                .containsAll(missing);
        throw new BookingException(allRecentlyExpired ? BookingErrorCode.E4007 : BookingErrorCode.E4006);
    }

    private CreatedOrder create(final Hold hold) {
        try {
            return pendingOrderCreator.create(hold);
        } catch (final DataIntegrityViolationException exception) {
            // 같은 회원·회차의 PENDING 주문이 그사이 생겼다(uk_orders_pending_member_performance). order_key·hold_key는 요청마다 새 값이다.
            throw new BookingException(BookingErrorCode.E5004);
        } catch (final PessimisticLockingFailureException exception) {
            // 좌석 집합이 엇갈린 두 주문의 선점이 교착돼 PostgreSQL이 이쪽을 끊었다(ADR 0023).
            throw new BookingException(BookingErrorCode.E6000);
        }
    }

    /**
     * 커밋된 주문의 좌석을 Redis에 선점으로 표시한다. 표시는 DB 선점 기한과 같은 절대 시각에 풀린다. 실패하면 로그만 남긴다(ADR 0026) — 주문은 이미 커밋됐고, 판매 정확성은 DB 선점이
     * 지킨다. 표시가 빠진 좌석은 주문자의 선택 키가 남은 선택 TTL(최대 5분) 동안 점유로 보이게 하고, 그 뒤 선점 기한까지는 비어 보여 그 좌석을 고른 사람이 주문에서 {@code E6000}을
     * 받는다.
     *
     * <p>실패 로그 문구는 표시 누락 건수를 세는 검색 조건이다(ADR 0026). 문구를 바꾸면 그 전 로그와 같은 조건으로 셀 수 없다.
     */
    private void markHeld(final Hold hold, final CreatedOrder created) {
        try {
            final LocalDateTime now = LocalDateTime.now(clock);
            final boolean marked = holdStore.markHeld(
                    hold.performanceId(),
                    hold.holdKey(),
                    hold.memberId(),
                    hold.expiresAt().atZone(clock.getZone()).toInstant(),
                    created.seats().stream()
                            .map(seat -> new SeatStatusEvent(
                                    hold.performanceId(),
                                    seat.performanceSeatId(),
                                    seat.seatId(),
                                    SeatStatusAction.HELD,
                                    now))
                            .toList());
            if (!marked) {
                log.debug("선점 기한이 지나 표시하지 않습니다. holdKey={}", hold.holdKey());
            }
        } catch (final RuntimeException exception) {
            log.warn("주문 생성 뒤 선점 표시에 실패했습니다. holdKey={}", hold.holdKey(), exception);
        }
    }
}
