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

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.OrderRemainingTime;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.order.usecase.BookingPreflightReader.Preflight;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 선택한 좌석으로 예매를 시작한다 — 좌석을 선점하고 결제를 기다리는 PENDING 주문을 만든다.
 *
 * <p>이 use case가 하는 일은 {@code Order} entity 하나를 만드는 것이 아니라 <b>주문 생성이라는 workflow를 조율</b>하는 것이다. 그래서 {@link #execute}를
 * 읽으면 검증 → 좌석 선점 → 주문 생성 → 실패 시 보상이라는 업무 순서가 그대로 보인다. HTTP 계약은 {@code POST /api/v1/orders}로 예전과 같다.
 *
 * <p><b>Redis 선점과 DB 주문은 하나의 트랜잭션이 아니다.</b> 이 method 전체에 {@code @Transactional}을 붙이지 않는다 — 그러면 Redis 왕복이 전부 DB 트랜잭션 안에
 * 들어가 connection을 오래 쥔다. 대신 경계를 셋으로 나눈다.
 *
 * <ul>
 *   <li>예매 전 확인(판매 정책·입장권·회원·좌석 판매 상태·표시값) — {@link BookingPreflightReader}의 짧은 읽기 트랜잭션
 *   <li>좌석 선점 — Redis. 본인 선택 확인과 선점이 스크립트 하나라 좌석 락이 없다
 *   <li>주문 생성 — {@link PendingOrderCreator}의 짧은 쓰기 트랜잭션
 *   <li>후처리 — 커밋 뒤 Redis 스크립트 하나로 선택을 거두고 HELD를 발행한다({@link #clearSelectionsAndPublishHeld})
 * </ul>
 *
 * <p><b>후처리는 이벤트 보관함(event publication)을 거치지 않는다</b>(2026-11-06). 보관함은 주문마다 DB 문장 다섯 개(저장·처리 중 표시·다시 읽기·기록 복사·삭제)를 썼는데,
 * 서버가 커밋과 후처리 사이에 죽었을 때 되살리는 시점이 약 5~6분 뒤(staleness 5분 + 재처리 1분)라 그때는 선택 키가 이미 만료됐고(5분) 화면은 SELECTED와 HELD를 같은 "점유"로
 * 그린다. 판매 정확성은 Redis 선점 키가 지킨다. 그래서 후처리는 실패해도 주문을 실패시키지 않고 로그만 남긴다.
 *
 * <p>마지막 구간이 실패하면 이미 만들어진 Redis 선점을 되돌린다({@link #releaseHold}). 두 저장소를 하나의 ACID 트랜잭션으로 묶을 수 없으므로 보상으로 맞춘다.
 *
 * <p><b>같은 회원·회차의 주문 생성을 락으로 줄 세우지 않는다.</b> 예전에는 흐름 전체를 회원·회차 분산 락으로 감쌌다(주문마다 Redis 왕복 3번, gatling-test capacity-log
 * 2026-10-19). 지금은 "회원·회차당 PENDING 주문 하나"를 DB 유일 인덱스({@code uk_orders_pending_member_performance})가 지키고, 같은 회원이 동시에 보낸
 * 두 번째 요청(더블클릭)은 어디서 부딪히든 예전과 같은 {@code E5004}를 받는다.
 *
 * <ul>
 *   <li>좌석 선점에서 같은 좌석 — 선점 저장이 "같은 회원의 선점"을 알려 준다({@link HoldStore.SaveResult#HELD_BY_SAME_MEMBER})
 *   <li>본인 선택 확인에서 — 앞 주문의 후처리가 선택을 지웠다. 후처리는 앞 주문이 커밋된 뒤에만 돌므로 그때만 진행 중 주문을 확인한다
 *   <li>주문 저장에서 다른 좌석 — 유일 인덱스가 막고, 이 요청의 선점을 되돌린다
 * </ul>
 *
 * 남는 차이: 앞 요청이 선점 뒤 주문 저장에서 실패하는 드문 경우, 그 사이에 온 요청도 {@code E5004}를 받는다(예전에는 기다렸다가 진행할 수 있었다). 만료 시각이 지났지만 청소(5초 간격)가 아직
 * 정리하지 않은 PENDING이 있으면 그 몇 초 동안 같은 회원·회차 주문도 {@code E5004}다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreateOrderUseCase {
    private final BookingPreflightReader bookingPreflightReader;
    private final HoldStore holdStore;
    private final TimeOrderedKeys timeOrderedKeys;
    private final SeatSelectionStore seatSelectionStore;
    private final PendingOrderCreator pendingOrderCreator;
    private final OrderRepository orderRepository;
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
        final RequestedSeatIds requestedSeatIds = new RequestedSeatIds(input.seatIds());
        final LocalDateTime now = LocalDateTime.now(clock);

        // 1. 예매를 시작해도 되는가. 판매 정책·입장권·회원·좌석 판매 상태를 확인하고 주문에 남길 표시값을 읽는다.
        //    connection을 한 번만 빌리는 읽기 트랜잭션이다.
        final Preflight preflight = bookingPreflightReader.read(
                input.memberId(), input.performanceId(), requestedSeatIds, input.admissionToken(), now);

        // 2. 본인이 선택 중인 좌석만 선점한다(Redis). 본인 선택 확인과 선점은 저장소 스크립트 하나라 좌석 락이 없다.
        final Duration holdDuration = preflight.policy().holdDuration();
        final Hold hold = holdSeats(input, requestedSeatIds, holdDuration, now);

        // 3. PENDING 주문을 만든다(DB 한 트랜잭션). 실패하면 2의 선점을 되돌린다.
        final String orderKey;
        try {
            orderKey = pendingOrderCreator.create(
                    input.memberId(),
                    input.performanceId(),
                    hold,
                    preflight.performanceSeats(),
                    preflight.saleSnapshot());
        } catch (final DataIntegrityViolationException exception) {
            // 같은 회원·회차의 PENDING 주문이 그사이 생겼다(uk_orders_pending_member_performance). ORDERS의 다른 유니크(order_key, hold_key)는
            // 요청마다 새 시간순 UUID라 여기 걸리지 않는다.
            releaseHold(hold, exception);
            throw new BookingException(BookingErrorCode.E5004);
        } catch (final PessimisticLockingFailureException exception) {
            // 좌석 집합이 엇갈린 두 주문의 좌석 임대가 교착돼 PostgreSQL이 이쪽을 끊었다(ADR 0023). Redis hold가 막지 못한 경합이라 좌석 충돌로 답한다.
            releaseHold(hold, exception);
            throw new BookingException(BookingErrorCode.E6000);
        } catch (final RuntimeException exception) {
            releaseHold(hold, exception);
            throw exception;
        }

        // 4. 커밋 뒤 후처리. 선점자의 선택을 거두고 HELD를 발행한다.
        clearSelectionsAndPublishHeld(input.memberId(), hold, preflight.performanceSeats());

        return new Output(
                orderKey,
                OrderState.PENDING,
                hold.expiresAt(),
                OrderRemainingTime.seconds(OrderState.PENDING, hold.expiresAt(), LocalDateTime.now(clock)));
    }

    /**
     * 본인이 선택 중인 좌석으로만 선점한다(ADR 0021). 확인과 선점이 저장소 스크립트 하나라 그 사이에 선택이 해제되고 남이 다시 고른 좌석을 선점할 수 없다.
     *
     * <p>스크립트는 "본인이 선택 중이 아님"(E4006)만 안다. 선택 시간이 지나 풀린 것(E4007)인지는 실패했을 때만 선택 기록을 따로 읽어 가른다 — 정상 주문은 Redis를 한 번만 부른다.
     *
     * <p>유효 시간은 판매 정책이 정하고 {@code expiresAt}으로 표현한다. 이 값을 Redis TTL로 적용하는 일은 {@link HoldStore} 구현이 한다.
     */
    private Hold holdSeats(
            final Input input,
            final RequestedSeatIds requestedSeatIds,
            final Duration holdDuration,
            final LocalDateTime now) {
        final Hold hold = new Hold(
                timeOrderedKeys.next("HOLD-"),
                input.memberId(),
                input.performanceId(),
                requestedSeatIds.toList(),
                now.plus(holdDuration));
        return switch (holdStore.saveIfAbsent(hold, holdDuration)) {
            case SAVED -> hold;
            case HELD_BY_OTHER -> throw new BookingException(BookingErrorCode.E6000);
            // 같은 회원의 다른 주문 생성이 이 좌석을 먼저 잡았다(더블클릭 등). 그 주문이 진행 중이거나 이미 끝났어도 진행 중 주문 오류로 답한다.
            case HELD_BY_SAME_MEMBER -> throw new BookingException(BookingErrorCode.E5004);
            case NOT_SELECTED -> {
                // 같은 회원·회차의 PENDING 주문이 있으면 앞 주문의 후처리가 선택을 지운 것이다. 진행 중 주문 오류로 답한다.
                // 후처리는 앞 주문이 커밋된 뒤에만 도므로 실패한 요청에서만 DB를 한 번 더 읽는다.
                if (orderRepository.existsPendingByMemberIdAndPerformanceId(input.memberId(), input.performanceId())) {
                    throw new BookingException(BookingErrorCode.E5004);
                }
                throw new BookingException(notSelectedError(input, requestedSeatIds.toList()));
            }
        };
    }

    /**
     * 선점 스크립트가 "본인이 선택 중이 아님"을 알렸을 때 오류를 가른다(ADR 0021). 빠진 좌석이 모두 최근에 선택 시간이 지나 풀린 것이면 E4007, 하나라도 선택한 적 없거나 남이
     * 선택한 좌석이면 E4006이다. 그사이 다시 모두 선택돼 있으면 E4006 그대로다. 만료 기록은 빠진 좌석이 있을 때만 읽는다.
     */
    private BookingErrorCode notSelectedError(final Input input, final List<Long> seatIds) {
        final String memberKey = input.memberId().toString();
        final Set<Long> selected = seatSelectionStore.getSelectedSeatIdsByMember(input.performanceId(), memberKey);
        final List<Long> missing =
                seatIds.stream().filter(seatId -> !selected.contains(seatId)).toList();
        if (!missing.isEmpty()
                && seatSelectionStore
                        .getRecentlyExpiredSeatIdsByMember(input.performanceId(), memberKey)
                        .containsAll(missing)) {
            return BookingErrorCode.E4007;
        }
        return BookingErrorCode.E4006;
    }

    /**
     * 주문이 커밋된 뒤 선점자의 좌석 선택을 거두고 HELD를 발행한다. 실패하면 로그만 남긴다 — 주문은 이미 커밋됐고, 남은 선택은 5분 뒤 만료되며, 다른 사용자 화면은 이미 그 좌석을 SELECTED로
     * 점유 표시하고 있다.
     *
     * <p>"아직 이 hold인가" 확인과 선택 정리·발행은 저장소 스크립트 하나가 한다 — 좌석 락 없이도 이미 풀린 좌석에 HELD가 늦게 나가지 않는다. hold가 이미 끝났으면 아무것도 하지 않는다.
     */
    private void clearSelectionsAndPublishHeld(
            final Long memberId, final Hold hold, final List<PerformanceSeat> performanceSeats) {
        try {
            final LocalDateTime now = LocalDateTime.now(clock);
            final List<SeatStatusEvent> held = performanceSeats.stream()
                    .map(seat -> new SeatStatusEvent(
                            hold.performanceId(), seat.getId(), seat.getSeatId(), SeatStatusAction.HELD, now))
                    .toList();
            if (!holdStore.confirmHeld(hold.performanceId(), hold.holdKey(), memberId, held)) {
                log.debug("주문 생성 후처리를 건너뜁니다. hold가 이미 종료되었습니다. holdKey={}", hold.holdKey());
            }
        } catch (final RuntimeException exception) {
            log.warn("주문 생성 후처리(선택 정리·HELD 발행)에 실패했습니다. holdKey={}", hold.holdKey(), exception);
        }
    }

    /** 보상 실패가 원래 주문 생성 실패를 가리지 않도록, 해제 예외는 원인 예외에 suppressed로 붙이고 다시 던지지 않는다. */
    private void releaseHold(final Hold hold, final RuntimeException originalException) {
        try {
            holdStore.releaseWithoutNotice(hold.performanceId(), hold.holdKey(), hold.seatIds());
        } catch (final RuntimeException releaseException) {
            originalException.addSuppressed(releaseException);
            log.warn("hold 해제에 실패했습니다. holdKey={}", hold.holdKey(), releaseException);
        }
    }
}
