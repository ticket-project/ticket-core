package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.show.api.PerformanceSaleSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 주문 생성의 DB 구간이다. 주문과 주문 좌석이 한 트랜잭션에서 함께 커밋되거나 함께 사라진다.
 *
 * <p>{@code OrderCreated}는 더 발행하지 않는다(2026-11-06). 선택 정리·HELD 발행 후처리는 커밋 뒤 {@link CreateOrderUseCase}가 바로 한다 — 보관함을 거치면
 * 주문마다 DB 문장 다섯 개가 더 들었다.
 *
 * <p>Redis 선점은 이 트랜잭션 밖에서 이미 끝났다. 여기서 실패하면 호출자({@link com.ticket.booking.order.usecase.CreateOrderUseCase})가 그 선점을 보상
 * 해제한다.
 *
 * <p>주문 금액은 show가 준 표시값이 아니라 오직 {@link PerformanceSeat}의 {@code unitPrice}로 계산한다(ADR 0005) — 클라이언트가 보낸 가격도, show가 다시
 * 계산한 가격도 받지 않는다. 총액은 따로 더하지 않고 {@code Order.addOrderSeat}가 좌석 단가를 누적한다. 좌석은 Order aggregate의 자식이라 별도 Repository 없이
 * root를 저장할 때 함께 저장된다.
 *
 * <p><b>좌석의 최종 판정은 DB다</b>(ADR 0023). 주문을 저장하기 전에 같은 트랜잭션에서 좌석 임대를 적는다. Redis hold를 잃어 다른 활성 주문이 잡은 좌석이 비어 보여도 여기서
 * {@code E6000}으로 거절되고 트랜잭션이 롤백된다.
 */
@Service
@RequiredArgsConstructor
public class PendingOrderCreator {
    private final OrderRepository orderRepository;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final TimeOrderedKeys timeOrderedKeys;
    private final Clock clock;

    /** @return 만들어진 주문의 orderKey. 트랜잭션 밖에서 entity를 다시 만지지 않도록 필요한 값만 돌려준다 — lazy 연관을 트랜잭션 밖에서 읽는 경로를 애초에 만들지 않는다. */
    @Transactional
    public String create(
            final Long memberId,
            final Long performanceId,
            final Hold hold,
            final List<PerformanceSeat> performanceSeats,
            final PerformanceSaleSnapshot saleSnapshot) {
        leaseSeats(hold, performanceSeats);

        final Order order = new Order(
                memberId,
                performanceId,
                generateOrderKey(),
                hold.holdKey(),
                hold.expiresAt(),
                // ORDERS의 이 세 컬럼은 NOT NULL이다 -- 표시값이 없는 공연은 주문이 성립하지 않는다.
                // 여기서 막지 않으면 insert의 제약 위반이 CreateOrderUseCase에서 E5004로 번역된다.
                Objects.requireNonNull(saleSnapshot.showTitle(), "showTitle"),
                Objects.requireNonNull(saleSnapshot.performanceStartTime(), "performanceStartTime"),
                Objects.requireNonNull(saleSnapshot.venueName(), "venueName"));

        addSeatsToOrder(order, performanceSeats, saleSnapshot);

        // 선점 이력(hold_history)은 쓰지 않는다(2026-11-09). 읽는 곳이 없고 같은 내용이 orders·order_seats에 있다.
        return orderRepository.save(order).getOrderKey();
    }

    /** hold 만료 시각까지 좌석을 임대한다. 하나라도 못 적으면 다른 활성 주문의 좌석이다. Redis hold는 이 만료 시각보다 조금 늦게 풀리므로 정상 흐름에서는 실패하지 않는다. */
    private void leaseSeats(final Hold hold, final List<PerformanceSeat> performanceSeats) {
        final List<Long> ids =
                performanceSeats.stream().map(PerformanceSeat::getId).toList();
        final int leased =
                performanceSeatRepository.lease(ids, hold.holdKey(), hold.expiresAt(), LocalDateTime.now(clock));
        if (leased != ids.size()) {
            throw new BookingException(BookingErrorCode.E6000);
        }
    }

    private String generateOrderKey() {
        return timeOrderedKeys.next("ORDER-");
    }

    /** 주문 좌석마다 좌석 표시값과 등급 표시값을 붙여 Order에 더한다. 총액은 {@code addOrderSeat}가 좌석 단가로 누적한다. */
    private void addSeatsToOrder(
            final Order order,
            final List<PerformanceSeat> performanceSeats,
            final PerformanceSaleSnapshot saleSnapshot) {
        for (final PerformanceSeat seat : performanceSeats) {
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
