package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.OrderTerminated;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;

import lombok.RequiredArgsConstructor;

/** booking local 주문 조회와 취소를 하나의 짧은 쓰기 트랜잭션에서 수행한다. */
@Service
@RequiredArgsConstructor
public class CancelOrderUseCase {
    private final OrderRepository orderRepository;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    /** 취소는 좌석 선점도 같은 트랜잭션에서 바로 푼다(ADR 0023). 만료는 선점 기한이 이미 지났으므로 풀 것이 없다. */
    @Transactional
    public void execute(final OrderKeyInput input) {
        final Order order = orderRepository
                .findForUpdateByOrderKeyAndMemberId(input.orderKey(), input.memberId())
                .orElseThrow(() -> new BookingException(BookingErrorCode.E5003));
        // 만료 시각이 지난 PENDING은 이미 끝난 주문이다. 취소로 바꾸지 않고 청소가 EXPIRED로 바꾼다.
        final LocalDateTime now = LocalDateTime.now(clock);
        if (order.effectiveStatus(now) != OrderState.PENDING) {
            throw new BookingException(BookingErrorCode.E5002);
        }
        order.cancel(now);
        final Set<Long> performanceSeatIds = order.getOrderSeats().stream()
                .map(OrderSeat::getPerformanceSeatId)
                .collect(Collectors.toUnmodifiableSet());
        performanceSeatRepository.releaseHold(performanceSeatIds, order.getHoldKey(), now);
        eventPublisher.publishEvent(new OrderTerminated(
                UUID.randomUUID(),
                OrderTerminated.SCHEMA_VERSION,
                order.getId(),
                order.getMemberId(),
                order.getHoldKey(),
                performanceSeatIds,
                order.getStatus().name(),
                now.atZone(clock.getZone()).toInstant()));
    }
}
