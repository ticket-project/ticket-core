package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import com.ticket.booking.OrderTerminated;
import com.ticket.booking.OrdersExpired;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;

import lombok.RequiredArgsConstructor;

/**
 * 좌석은 Order aggregate가 직접 들고 있으므로 별도 조회 없이 {@link Order#getOrderSeats()}로 읽는다. 옛 구현은 {@code OrderSeatRepository}로 다시
 * 조회한 뒤 "다른 주문의 좌석이 섞였는지"를 방어 검사했지만, 컬렉션은 정의상 그 주문의 좌석만 담으므로 그 검사가 성립할 수 없어 함께 사라졌다.
 */
@Component
@RequiredArgsConstructor
public class OrderTerminationService {
    private final ApplicationEventPublisher eventPublisher;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final Clock clock;

    /** 취소는 좌석 임대도 같은 트랜잭션에서 바로 푼다(ADR 0023). 만료({@link #expireAll})는 임대 기한이 이미 지났으므로 풀 것이 없다. */
    public void cancel(final Order order, final LocalDateTime now) {
        order.cancel(now);
        performanceSeatRepository.endLease(performanceSeatIds(order.getOrderSeats()), order.getHoldKey(), now);
        publishTerminated(order, now);
    }

    /**
     * 주문들을 만료하고 {@link OrdersExpired} 하나를 발행한다. 주문 만료 청소의 묶음 하나가 한 번 부른다. 취소와 달리 주문마다 {@link OrderTerminated}를 내지 않는다 —
     * 후처리가 묶음당 한 번 돌게 하려는 것이다(docs/plans/order-expiration-batch.md D4).
     */
    public void expireAll(final List<Order> orders, final LocalDateTime now) {
        orders.forEach(order -> order.expire(now));
        eventPublisher.publishEvent(new OrdersExpired(
                UUID.randomUUID(),
                OrdersExpired.SCHEMA_VERSION,
                orders.stream().map(Order::getId).toList(),
                now.atZone(clock.getZone()).toInstant()));
    }

    private void publishTerminated(final Order order, final LocalDateTime now) {
        eventPublisher.publishEvent(new OrderTerminated(
                UUID.randomUUID(),
                OrderTerminated.SCHEMA_VERSION,
                order.getId(),
                order.getMemberId(),
                order.getHoldKey(),
                performanceSeatIds(order.getOrderSeats()),
                order.getStatus().name(),
                now.atZone(clock.getZone()).toInstant()));
    }

    private Set<Long> performanceSeatIds(final List<OrderSeat> orderSeats) {
        return orderSeats.stream().map(OrderSeat::getPerformanceSeatId).collect(Collectors.toUnmodifiableSet());
    }
}
