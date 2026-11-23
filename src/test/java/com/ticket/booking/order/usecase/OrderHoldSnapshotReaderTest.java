package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class OrderHoldSnapshotReaderTest {
    @Mock
    private OrderRepository orderRepository;

    @InjectMocks
    private OrderHoldSnapshotReader reader;

    @Test
    void 주문_좌석_순서를_유지하고_저장된_편성_식별자를_함께_담는다() {
        final LocalDateTime expiresAt = LocalDateTime.of(2026, 10, 1, 10, 10);
        final Order order = new Order(1L, 10L, "order-key", "hold-key", expiresAt, "공연", expiresAt, "공연장");
        order.addOrderSeat(902L, 20L, BigDecimal.TEN, "R", "R석", "20번");
        order.addOrderSeat(901L, 10L, BigDecimal.TEN, "R", "R석", "10번");
        when(orderRepository.findAllById(List.of(1L))).thenReturn(List.of(order));

        assertThat(reader.readAll(List.of(1L)))
                .containsExactly(new OrderHoldSnapshot(
                        10L,
                        "hold-key",
                        List.of(new OrderHoldSnapshot.Seat(902L, 20L), new OrderHoldSnapshot.Seat(901L, 10L))));
    }

    @Test
    void 여러_주문을_한_번에_읽어_hold_key와_함께_돌려준다() {
        final LocalDateTime expiresAt = LocalDateTime.of(2026, 10, 1, 10, 10);
        final Order first = new Order(1L, 10L, "order-1", "hold-1", expiresAt, "공연", expiresAt, "공연장");
        first.addOrderSeat(901L, 10L, BigDecimal.TEN, "R", "R석", "10번");
        final Order second = new Order(2L, 11L, "order-2", "hold-2", expiresAt, "공연", expiresAt, "공연장");
        second.addOrderSeat(902L, 20L, BigDecimal.TEN, "R", "R석", "20번");
        when(orderRepository.findAllById(List.of(1L, 2L, 3L))).thenReturn(List.of(first, second));

        assertThat(reader.readAll(List.of(1L, 2L, 3L)))
                .extracting(OrderHoldSnapshot::performanceId, OrderHoldSnapshot::holdKey)
                .containsExactly(tuple(10L, "hold-1"), tuple(11L, "hold-2"));
    }
}
