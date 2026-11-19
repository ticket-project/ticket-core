package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.OrderTerminated;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class CancelOrderUseCaseTest {
    @Mock
    private OrderRepository orderRepository;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-03-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private CancelOrderUseCase service;

    @BeforeEach
    void setUp() {
        service = new CancelOrderUseCase(orderRepository, performanceSeatRepository, eventPublisher, fixedClock);
    }

    @Test
    void execute는_짧은_쓰기_트랜잭션에서_실행된다() throws NoSuchMethodException {
        Transactional transactional = CancelOrderUseCase.class
                .getDeclaredMethod("execute", OrderKeyInput.class)
                .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
    }

    @Test
    void 취소하면_좌석_임대를_풀고_모든_좌석을_담은_종료_이벤트를_낸다() {
        final Order order = createOrder(10L, 100L, "hold-key");
        order.addOrderSeat(501L, 42L, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 1번");
        order.addOrderSeat(502L, 43L, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 2번");
        final LocalDateTime expectedNow = LocalDateTime.of(2026, 3, 15, 10, 0);
        when(orderRepository.findByOrderKeyAndMemberIdForUpdate("order-key", 1L))
                .thenReturn(Optional.of(order));

        service.execute(new OrderKeyInput("order-key", 1L));

        assertThat(order.getStatus()).isEqualTo(OrderState.CANCELED);
        // 취소는 좌석 임대를 같은 트랜잭션에서 바로 푼다(ADR 0023).
        verify(performanceSeatRepository).endLease(Set.of(501L, 502L), "hold-key", expectedNow);
        final ArgumentCaptor<OrderTerminated> captor = ArgumentCaptor.forClass(OrderTerminated.class);
        verify(eventPublisher).publishEvent(captor.capture());
        final OrderTerminated event = captor.getValue();
        assertThat(event.orderId()).isEqualTo(10L);
        assertThat(event.memberId()).isEqualTo(1L);
        assertThat(event.holdKey()).isEqualTo("hold-key");
        assertThat(event.performanceSeatIds()).isEqualTo(Set.of(501L, 502L));
        assertThat(event.reason()).isEqualTo("CANCELED");
        assertThat(event.occurredAt()).isEqualTo(fixedClock.instant());
    }

    @Test
    void 본인_주문이_없으면_권한예외를_던진다() {
        when(orderRepository.findByOrderKeyAndMemberIdForUpdate("missing", 1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.execute(new OrderKeyInput("missing", 1L)))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E5003);
    }

    @Test
    void 결제_대기가_아닌_주문은_취소를_거절한다() {
        final Order order = createOrder(10L, 100L, "hold-key");
        ReflectionTestUtils.setField(order, "status", OrderState.CANCELED);
        when(orderRepository.findByOrderKeyAndMemberIdForUpdate("order-key", 1L))
                .thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.execute(new OrderKeyInput("order-key", 1L)))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E5002);

        verifyNoInteractions(performanceSeatRepository, eventPublisher);
    }

    /** 만료 시각이 지난 PENDING은 청소 전이어도 이미 끝난 주문이다. 취소로 바꾸지 않고 청소가 EXPIRED로 바꾼다. */
    @Test
    void 만료_시각이_지난_결제_대기_주문은_취소를_거절한다() {
        final Order order = new Order(
                1L,
                100L,
                "order-key",
                "hold-key",
                LocalDateTime.now(fixedClock),
                "show-title",
                LocalDateTime.now(fixedClock).plusDays(1),
                "venue-name");
        when(orderRepository.findByOrderKeyAndMemberIdForUpdate("order-key", 1L))
                .thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.execute(new OrderKeyInput("order-key", 1L)))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E5002);

        verifyNoInteractions(performanceSeatRepository, eventPublisher);
    }

    private Order createOrder(final Long id, final Long performanceId, final String holdKey) {
        final Order order = new Order(
                1L,
                performanceId,
                "order-key",
                holdKey,
                LocalDateTime.now().plusMinutes(5),
                "show-title",
                LocalDateTime.now().plusDays(1),
                "venue-name");
        ReflectionTestUtils.setField(order, "id", id);
        return order;
    }
}
