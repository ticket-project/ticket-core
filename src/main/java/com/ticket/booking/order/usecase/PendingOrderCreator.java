package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.OrderCreated;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.HeldSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.member.api.MemberLookupApi;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 주문 생성의 DB 구간이자 좌석 판정이다(ADR 0024). 회원 확인, 좌석 선점, 주문·주문 좌석 저장, {@link OrderCreated} 발행을 쓰기 트랜잭션 하나에서 한다. 주문과 주문 좌석과 선점과
 * publication이 함께 커밋되거나 함께 사라진다. Redis 선점 표시는 커밋 뒤 그 publication의 listener가 비동기로 쓴다(ADR 0025). 그래서 Redis를 기다리는 동안
 * connection을 쥐지 않고(gatling-test capacity-log P-013), 실패해도 되돌릴 것이 없다.
 *
 * <p>좌석 선점 UPDATE가 판매 가능 확인과 단가·등급 읽기를 함께 한다({@code RETURNING}, D6).
 *
 * <p>주문 금액은 show가 준 표시값이 아니라 선점한 판매 좌석의 {@code unitPrice}로만 계산한다(ADR 0005). 총액은 따로 더하지 않고 {@code Order.addOrderSeat}가
 * 좌석 단가를 누적한다. 좌석은 Order aggregate의 자식이라 별도 Repository 없이 root를 저장할 때 함께 저장된다.
 *
 * <p><b>좌석의 최종 판정은 DB다</b>(ADR 0023). Redis hold를 잃어 다른 활성 주문이 잡은 좌석이 비어 보여도 선점에서 {@code E6000}으로 거절되고 트랜잭션이 롤백된다.
 */
@Service
@RequiredArgsConstructor
public class PendingOrderCreator {
    private final MemberLookupApi memberLookupApi;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final PerformanceSaleInfoApi performanceSaleInfoApi;
    private final OrderRepository orderRepository;
    private final TimeOrderedKeys timeOrderedKeys;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    /** 주문을 만들고 orderKey를 돌려준다. 트랜잭션 밖에서 entity를 다시 만지지 않도록 값만 돌려준다. */
    @Transactional
    public String create(final Hold hold) {
        // 1. 예매할 수 있는 회원인가. 인증은 토큰의 서명·만료만 보므로 탈퇴 회원은 여기서 걸러진다 --
        //    좌석을 DB에 실제로 적기 직전, 이 트랜잭션 안에서 한 번만 확인한다.
        memberLookupApi.requireActive(hold.memberId());

        // 2. 좌석 선점. 판매 가능 확인과 주문에 남길 단가·등급 읽기를 함께 한다.
        final List<HeldSeat> seats = holdSeats(hold);

        // 3. 주문에 남길 표시값(공연·공연장 이름, 등급, 좌석 라벨). 회차 단위 값은 캐시다. 금액은 여기서 오지 않는다(ADR 0005).
        final PerformanceSaleSnapshot saleSnapshot =
                performanceSaleInfoApi.getSaleSnapshot(hold.performanceId(), Set.copyOf(hold.seatIds()));

        final Order order = new Order(
                hold.memberId(),
                hold.performanceId(),
                timeOrderedKeys.next("ORDER-"),
                hold.holdKey(),
                hold.expiresAt(),
                // ORDERS의 이 세 컬럼은 NOT NULL이다 -- 표시값이 없는 공연은 주문이 성립하지 않는다.
                // 여기서 막지 않으면 insert의 제약 위반이 CreateOrderUseCase에서 E5004로 번역된다.
                Objects.requireNonNull(saleSnapshot.showTitle(), "showTitle"),
                Objects.requireNonNull(saleSnapshot.performanceStartTime(), "performanceStartTime"),
                Objects.requireNonNull(saleSnapshot.venueName(), "venueName"));

        addSeatsToOrder(order, seats, saleSnapshot);

        // 선점 이력(hold_history)은 쓰지 않는다(2026-11-09). 읽는 곳이 없고 같은 내용이 orders·order_seats에 있다.
        final Order saved = orderRepository.save(order);

        // 4. Redis 선점 표시를 맡길 이벤트. 같은 트랜잭션에서 publication으로 저장된다(ADR 0025).
        eventPublisher.publishEvent(orderCreated(saved, hold, seats));
        return saved.getOrderKey();
    }

    private OrderCreated orderCreated(final Order order, final Hold hold, final List<HeldSeat> seats) {
        return new OrderCreated(
                UUID.randomUUID(),
                OrderCreated.SCHEMA_VERSION,
                order.getId(),
                hold.memberId(),
                hold.holdKey(),
                seats.stream().map(HeldSeat::getId).collect(Collectors.toUnmodifiableSet()),
                clock.instant(),
                hold.performanceId(),
                seats.stream().map(HeldSeat::getSeatId).toList(),
                seats.stream().collect(Collectors.toUnmodifiableMap(HeldSeat::getSeatId, HeldSeat::getId)),
                hold.expiresAt().atZone(clock.getZone()).toInstant());
    }

    /**
     * hold 만료 시각까지 좌석을 선점한다. 요청 좌석은 본인 선택이라 선택 API가 이 회차의 판매 가능 좌석임을 이미 확인했다. 그래서 못 적은 좌석은 다른 활성 주문의 좌석으로 본다. 돌려받는 행의
     * 순서는 정해져 있지 않아 좌석 번호순으로 맞춘다.
     */
    private List<HeldSeat> holdSeats(final Hold hold) {
        final List<HeldSeat> held = performanceSeatRepository.holdAvailableSeats(
                hold.performanceId(), hold.seatIds(), hold.holdKey(), hold.expiresAt(), LocalDateTime.now(clock));
        if (held.size() != hold.seatIds().size()) {
            // 다른 활성 주문이 잡은 좌석이다. 이 회원의 PENDING 주문이 있으면(더블클릭) 진행 중 주문 오류로 답한다 -- 회원·회차당 PENDING은 하나라
            // 어느 좌석을 겹쳤든 이 요청은 성립하지 않는다. 트랜잭션은 롤백된다.
            throw new BookingException(
                    orderRepository.existsByMemberIdAndPerformanceIdAndStatus(
                                    hold.memberId(), hold.performanceId(), OrderState.PENDING)
                            ? BookingErrorCode.E5004
                            : BookingErrorCode.E6000);
        }
        return held.stream().sorted(Comparator.comparing(HeldSeat::getSeatId)).toList();
    }

    /** 주문 좌석마다 좌석 표시값과 등급 표시값을 붙여 Order에 더한다. 총액은 {@code addOrderSeat}가 좌석 단가로 누적한다. */
    private void addSeatsToOrder(
            final Order order, final List<HeldSeat> seats, final PerformanceSaleSnapshot saleSnapshot) {
        for (final HeldSeat seat : seats) {
            final PerformanceSaleSnapshot.SeatInfo seatInfo =
                    saleSnapshot.seatInfoBySeatId().get(seat.getSeatId());
            if (seatInfo == null) {
                throw new IllegalStateException("좌석 표시값을 찾을 수 없습니다. seatId=" + seat.getSeatId());
            }
            final PerformanceSaleSnapshot.GradeInfo gradeInfo =
                    saleSnapshot.gradeInfoByPerformanceGradeId().get(seat.getPerformanceGradeId());
            if (gradeInfo == null) {
                throw new IllegalStateException(
                        "등급 표시값을 찾을 수 없습니다. performanceGradeId=" + seat.getPerformanceGradeId());
            }
            order.addOrderSeat(
                    seat.getId(),
                    seat.getSeatId(),
                    seat.getUnitPrice(),
                    gradeInfo.gradeCode(),
                    gradeInfo.gradeName(),
                    seatInfo.label());
        }
    }
}
