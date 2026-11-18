package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.ticket.booking.OrderTerminated;
import com.ticket.booking.OrdersExpired;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;

@ExtendWith(MockitoExtension.class)
class OrderTerminationServiceTest {
    private static final LocalDateTime FIXED_NOW = LocalDateTime.of(2026, 3, 15, 10, 0);
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-03-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @Test
    void cancel_changes_state_and_publishes_order_terminated() {
        final Order order = order(10L, "hold-key");
        final OrderSeat orderSeat = order.addOrderSeat(501L, 42L, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 1번");

        service().cancel(order, FIXED_NOW);

        assertThat(order.getStatus()).isEqualTo(OrderState.CANCELED);
        assertThat(order.getOrderSeats()).containsExactly(orderSeat);
        final OrderTerminated event = capturedEvent();
        assertThat(event.orderId()).isEqualTo(10L);
        assertThat(event.memberId()).isEqualTo(1L);
        assertThat(event.holdKey()).isEqualTo("hold-key");
        assertThat(event.performanceSeatIds()).isEqualTo(Set.of(501L));
        assertThat(event.reason()).isEqualTo("CANCELED");
        // 취소는 좌석 임대를 같은 트랜잭션에서 바로 푼다(ADR 0023).
        verify(performanceSeatRepository).endLease(Set.of(501L), "hold-key", FIXED_NOW);
        assertThat(event.occurredAt())
                .isEqualTo(FIXED_NOW.atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }

    /** 만료는 주문마다 OrderTerminated를 내지 않고 묶음 하나에 OrdersExpired 하나를 낸다. 후처리가 묶음당 한 번 돌게 하려는 것이다. */
    @Test
    void expireAll_changes_state_and_publishes_one_orders_expired() {
        // 만료는 만료 시각이 지난 뒤에만 가능하다. 이 주문들은 FIXED_NOW에 이미 만료 시각을 지났다.
        final Order first = expiredOrder(10L, "hold-key-1");
        final Order second = expiredOrder(11L, "hold-key-2");

        service().expireAll(List.of(first, second), FIXED_NOW);

        assertThat(first.getStatus()).isEqualTo(OrderState.EXPIRED);
        assertThat(second.getStatus()).isEqualTo(OrderState.EXPIRED);
        final ArgumentCaptor<OrdersExpired> captor = ArgumentCaptor.forClass(OrdersExpired.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().orderIds()).containsExactly(10L, 11L);
        assertThat(captor.getValue().occurredAt())
                .isEqualTo(FIXED_NOW.atZone(ZoneId.of("Asia/Seoul")).toInstant());
        // 만료된 주문의 임대는 기한이 이미 지났다. 풀 것이 없다.
        verify(performanceSeatRepository, never()).endLease(any(), any(), any());
    }

    @Test
    void 여러_좌석의_performanceSeatId가_모두_종료_이벤트에_담긴다() {
        final Order order = order(10L, "hold-key");
        final OrderSeat first = order.addOrderSeat(501L, 42L, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 1번");
        final OrderSeat second = order.addOrderSeat(502L, 43L, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 2번");

        service().cancel(order, FIXED_NOW);

        assertThat(order.getOrderSeats()).containsExactly(first, second);
        assertThat(capturedEvent().performanceSeatIds()).isEqualTo(Set.of(501L, 502L));
    }

    private OrderTerminated capturedEvent() {
        final ArgumentCaptor<OrderTerminated> captor = ArgumentCaptor.forClass(OrderTerminated.class);
        verify(eventPublisher).publishEvent(captor.capture());
        return captor.getValue();
    }

    private OrderTerminationService service() {
        return new OrderTerminationService(eventPublisher, performanceSeatRepository, FIXED_CLOCK);
    }

    /** 이미 만료 시각이 지난 PENDING 주문이다. */
    private Order expiredOrder(final Long id, final String holdKey) {
        final Order order = new Order(
                1L,
                100L,
                "order-" + id,
                holdKey,
                FIXED_NOW.minusMinutes(5),
                "show-title",
                FIXED_NOW.plusDays(1),
                "venue-name");
        ReflectionTestUtils.setField(order, "id", id);
        return order;
    }

    private Order order(final Long id, final String holdKey) {
        final Order order = new Order(
                1L,
                100L,
                "order-" + id,
                holdKey,
                FIXED_NOW.plusMinutes(5),
                "show-title",
                FIXED_NOW.plusDays(1),
                "venue-name");
        ReflectionTestUtils.setField(order, "id", id);
        return order;
    }
}
