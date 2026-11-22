package com.ticket.booking.order.usecase;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.api.OrderNotConfirmableException;
import com.ticket.booking.api.OrderPaymentApi;
import com.ticket.booking.api.PayableOrder;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;

import lombok.RequiredArgsConstructor;

/** {@link OrderPaymentApi}의 booking 소유 구현이다(ADR 0025). */
@Service
@RequiredArgsConstructor
public class OrderPaymentService implements OrderPaymentApi {
    private final OrderRepository orderRepository;
    private final PerformanceSeatRepository performanceSeatRepository;

    @Override
    public Optional<PayableOrder> findPayableOrder(
            final String orderKey, final long memberId, final LocalDateTime now) {
        return orderRepository
                .findByOrderKeyAndMemberId(orderKey, memberId)
                .map(order -> new PayableOrder(
                        order.getId(), order.getTotalAmount(), order.effectiveStatus(now) == OrderState.PENDING));
    }

    /** 취소·만료와 같은 순서(주문 잠금 → 좌석)로 잠근다. 좌석은 임대 기한과 소유를 조건으로 한 문장에서 확정한다(ADR 0023). */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void confirmPaidOrder(final String orderKey, final long memberId, final LocalDateTime now) {
        final Order order = orderRepository
                .findForUpdateByOrderKeyAndMemberId(orderKey, memberId)
                .orElseThrow(() -> new OrderNotConfirmableException("주문이 없습니다. orderKey=" + orderKey));
        if (order.effectiveStatus(now) != OrderState.PENDING) {
            throw new OrderNotConfirmableException(
                    "결제 대기 주문이 아닙니다. orderKey=" + orderKey + ", status=" + order.effectiveStatus(now));
        }
        final List<Long> performanceSeatIds = order.getOrderSeats().stream()
                .map(OrderSeat::getPerformanceSeatId)
                .toList();
        final int reserved = performanceSeatRepository.reserveLeasedSeats(performanceSeatIds, order.getHoldKey(), now);
        if (reserved != performanceSeatIds.size()) {
            throw new OrderNotConfirmableException("임대가 이 주문 것이 아닌 좌석이 있습니다. orderKey=" + orderKey + ", reserved="
                    + reserved + "/" + performanceSeatIds.size());
        }
        order.confirm(now);
    }
}
