package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.ticket.booking.OrdersExpired;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.order.usecase.ExpireOrderUseCase.OrderExpirationFailedException;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class ExpireOrderUseCaseTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 15, 10, 0);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private ExpireOrderUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new ExpireOrderUseCase(orderRepository, eventPublisher, CLOCK);
    }

    @Test
    void 잠글_만료_주문이_없으면_빈_값이다() {
        when(orderRepository.findNextExpirableForUpdateSkipLocked(NOW, 0L)).thenReturn(Optional.empty());

        assertThat(useCase.expireNext(NOW, 0L)).isEmpty();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 잠근_만료_주문을_만료하고_id를_돌려준다() {
        final Order order = order(10L, NOW.minusSeconds(1));
        when(orderRepository.findNextExpirableForUpdateSkipLocked(NOW, 3L)).thenReturn(Optional.of(order));

        assertThat(useCase.expireNext(NOW, 3L)).contains(new ExpireOrderUseCase.ExpiredOrder(10L, NOW.minusSeconds(1)));
        assertThat(order.getStatus()).isEqualTo(OrderState.EXPIRED);
        assertThat(publishedEvent().orderIds()).containsExactly(10L);
        verify(orderRepository).flush();
    }

    /** 커밋 때 날 실패(예: serialized_event 길이 초과)를 flush로 앞당겨, 어느 주문인지 아는 예외로 바꾼다. */
    @Test
    void flush가_실패해도_주문_id를_실은_예외를_던진다() {
        final Order order = order(10L, NOW.minusSeconds(1));
        when(orderRepository.findNextExpirableForUpdateSkipLocked(NOW, 0L)).thenReturn(Optional.of(order));
        doThrow(new IllegalStateException("value too long"))
                .when(orderRepository)
                .flush();

        assertThatThrownBy(() -> useCase.expireNext(NOW, 0L))
                .isInstanceOfSatisfying(
                        OrderExpirationFailedException.class,
                        e -> assertThat(e.orderId()).isEqualTo(10L));
    }

    @Test
    void 묶음은_잠근_만료_주문을_모두_만료하고_id_순으로_돌려준다() {
        final Order first = order(10L, NOW.minusSeconds(2));
        final Order second = order(11L, NOW.minusSeconds(1));
        when(orderRepository.findExpirableForUpdateSkipLocked(NOW, 3L, ExpireOrderUseCase.BATCH_SIZE))
                .thenReturn(List.of(first, second));

        assertThat(useCase.expireBatch(NOW, 3L))
                .containsExactly(
                        new ExpireOrderUseCase.ExpiredOrder(10L, NOW.minusSeconds(2)),
                        new ExpireOrderUseCase.ExpiredOrder(11L, NOW.minusSeconds(1)));
        assertThat(first.getStatus()).isEqualTo(OrderState.EXPIRED);
        assertThat(second.getStatus()).isEqualTo(OrderState.EXPIRED);
        // 주문마다 OrderTerminated를 내지 않고 묶음 하나에 OrdersExpired 하나를 낸다. 후처리가 묶음당 한 번 돌게 하려는 것이다.
        final OrdersExpired event = publishedEvent();
        assertThat(event.orderIds()).containsExactly(10L, 11L);
        assertThat(event.occurredAt()).isEqualTo(CLOCK.instant());
    }

    /** 실패한 주문의 id가 있어야 청소가 그 주문을 지나 뒤로 넘어간다. */
    @Test
    void 만료가_실패하면_주문_id를_실은_예외를_던진다() {
        final Order order = order(10L, NOW.minusSeconds(1));
        when(orderRepository.findNextExpirableForUpdateSkipLocked(NOW, 0L)).thenReturn(Optional.of(order));
        doThrow(new IllegalStateException("boom")).when(eventPublisher).publishEvent(any(Object.class));

        assertThatThrownBy(() -> useCase.expireNext(NOW, 0L))
                .isInstanceOfSatisfying(
                        OrderExpirationFailedException.class,
                        e -> assertThat(e.orderId()).isEqualTo(10L))
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    private OrdersExpired publishedEvent() {
        final ArgumentCaptor<OrdersExpired> captor = ArgumentCaptor.forClass(OrdersExpired.class);
        verify(eventPublisher).publishEvent(captor.capture());
        return captor.getValue();
    }

    private Order order(final Long id, final LocalDateTime expiresAt) {
        final Order order = new Order(
                1L, 100L, "order-key", "hold-key", expiresAt, "show-title", expiresAt.plusDays(1), "venue-name");
        ReflectionTestUtils.setField(order, "id", id);
        return order;
    }
}
