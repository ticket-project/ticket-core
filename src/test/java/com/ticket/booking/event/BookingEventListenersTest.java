package com.ticket.booking.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;

import com.ticket.booking.OrderTerminated;
import com.ticket.booking.OrdersExpired;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.order.usecase.OrderHoldSnapshot;
import com.ticket.booking.order.usecase.OrderHoldSnapshotReader;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;

/**
 * listener 멱등성과 stale-event 방어를 고정한다.
 *
 * <p>{@link BookingEventListeners}는 {@code OrderTerminated}의 {@code orderId}로 현재 저장된 order·orderSeat를 다시 읽는다. hold 해제
 * 자체의 멱등 로직은 저장소 스크립트(RedissonHoldStoreIntegrationTest)가 고정하므로, 여기서는 listener가 해제에 올바른 입력을 넘기는지와 존재하지 않는 주문에 대해 아무
 * 부수효과도 일으키지 않는지를 본다.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class BookingEventListenersTest {
    @Mock
    private OrderHoldSnapshotReader orderHoldSnapshotReader;

    @Mock
    private HoldStore holdStore;

    private final Clock clock = Clock.fixed(Instant.parse("2026-03-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    private BookingEventListeners listeners;

    @BeforeEach
    void setUp() {
        listeners = new BookingEventListeners(orderHoldSnapshotReader, holdStore, clock);
    }

    /** listener 자체가 DB 트랜잭션을 열면 Redis·WebSocket 작업이 booking connection을 쥔 채로 실행된다. */
    @Test
    void listener는_자기_DB_트랜잭션을_열지_않는다() throws NoSuchMethodException {
        assertThat(BookingEventListeners.class
                        .getDeclaredMethod("on", OrderTerminated.class)
                        .getAnnotation(ApplicationModuleListener.class)
                        .propagation())
                .isEqualTo(Propagation.NOT_SUPPORTED);
    }

    @Test
    void OrderTerminated_주문이_없으면_아무_후처리도_하지_않는다() {
        final OrderTerminated event = orderTerminated(11L, "hold-key");
        when(orderHoldSnapshotReader.read(11L)).thenReturn(Optional.empty());

        listeners.on(event);

        verifyNoInteractions(holdStore);
    }

    @Test
    void OrderTerminated는_현재_DB_상태로_해제_입력을_만들어_hold를_해제한다() {
        final OrderTerminated event = orderTerminated(11L, "hold-key");
        final Order order = order(11L, 200L, "hold-key", LocalDateTime.of(2026, 3, 15, 10, 10));
        addOrderSeat(order, 501L, 42L);
        when(orderHoldSnapshotReader.read(11L)).thenReturn(Optional.of(snapshotOf(order)));

        listeners.on(event);

        // 좌석마다 performanceSeatId를 실은 RELEASED를 해제 스크립트에 넘긴다.
        verify(holdStore)
                .release(
                        200L,
                        "hold-key",
                        List.of(new SeatStatusEvent(
                                200L, 501L, 42L, SeatStatusAction.RELEASED, LocalDateTime.now(clock))));
    }

    @Test
    void 만료_묶음_listener도_자기_DB_트랜잭션을_열지_않는다() throws NoSuchMethodException {
        assertThat(BookingEventListeners.class
                        .getDeclaredMethod("on", OrdersExpired.class)
                        .getAnnotation(ApplicationModuleListener.class)
                        .propagation())
                .isEqualTo(Propagation.NOT_SUPPORTED);
    }

    /** 만료 묶음은 이벤트에 hold key가 없다. DB에서 읽은 주문의 hold key로 주문마다 해제한다. */
    @Test
    void OrdersExpired는_묶음의_주문을_한_번에_읽어_주문마다_hold를_해제한다() {
        final Order first = order(11L, 200L, "hold-1", LocalDateTime.of(2026, 3, 15, 10, 10));
        addOrderSeat(first, 501L, 42L);
        final Order second = order(12L, 201L, "hold-2", LocalDateTime.of(2026, 3, 15, 10, 10));
        addOrderSeat(second, 601L, 52L);
        when(orderHoldSnapshotReader.readAll(List.of(11L, 12L)))
                .thenReturn(List.of(snapshotOf(first), snapshotOf(second)));

        listeners.on(ordersExpired(11L, 12L));

        verify(holdStore).release(200L, "hold-1", List.of(released(200L, 501L, 42L)));
        verify(holdStore).release(201L, "hold-2", List.of(released(201L, 601L, 52L)));
    }

    /** 한 주문의 해제가 실패해도 나머지는 해제한다. 예외는 마지막에 던져 publication이 FAILED로 남고 묶음 전체가 다시 처리된다. */
    @Test
    void OrdersExpired는_한_주문이_실패해도_나머지를_해제하고_실패를_던진다() {
        final Order first = order(11L, 200L, "hold-1", LocalDateTime.of(2026, 3, 15, 10, 10));
        addOrderSeat(first, 501L, 42L);
        final Order second = order(12L, 201L, "hold-2", LocalDateTime.of(2026, 3, 15, 10, 10));
        addOrderSeat(second, 601L, 52L);
        when(orderHoldSnapshotReader.readAll(List.of(11L, 12L)))
                .thenReturn(List.of(snapshotOf(first), snapshotOf(second)));
        doThrow(new IllegalStateException("redis down"))
                .when(holdStore)
                .release(200L, "hold-1", List.of(released(200L, 501L, 42L)));

        assertThatThrownBy(() -> listeners.on(ordersExpired(11L, 12L))).hasMessage("redis down");
        verify(holdStore).release(201L, "hold-2", List.of(released(201L, 601L, 52L)));
    }

    private SeatStatusEvent released(final long performanceId, final long performanceSeatId, final long seatId) {
        return new SeatStatusEvent(
                performanceId, performanceSeatId, seatId, SeatStatusAction.RELEASED, LocalDateTime.now(clock));
    }

    private OrdersExpired ordersExpired(final Long... orderIds) {
        return new OrdersExpired(UUID.randomUUID(), OrdersExpired.SCHEMA_VERSION, List.of(orderIds), Instant.now());
    }

    /** listener는 entity가 아니라 짧은 읽기 트랜잭션에서 완성된 값을 받는다. */
    private OrderHoldSnapshot snapshotOf(final Order order) {
        return new OrderHoldSnapshot(
                order.getPerformanceId(),
                order.getHoldKey(),
                order.getOrderSeats().stream().map(OrderSeat::getSeatId).toList(),
                order.getOrderSeats().stream()
                        .collect(Collectors.toMap(OrderSeat::getSeatId, OrderSeat::getPerformanceSeatId)));
    }

    private OrderTerminated orderTerminated(final long orderId, final String holdKey) {
        return new OrderTerminated(
                UUID.randomUUID(),
                OrderTerminated.SCHEMA_VERSION,
                orderId,
                20L,
                holdKey,
                Set.of(501L),
                "CANCELED",
                Instant.now());
    }

    private Order order(final Long id, final Long performanceId, final String holdKey, final LocalDateTime expiresAt) {
        final Order order = new Order(
                20L,
                performanceId,
                "order-" + id,
                holdKey,
                expiresAt,
                "show-title",
                expiresAt.minusDays(1),
                "venue-name");
        ReflectionTestUtils.setField(order, "id", id);
        return order;
    }

    private void addOrderSeat(final Order order, final Long performanceSeatId, final Long seatId) {
        order.addOrderSeat(performanceSeatId, seatId, BigDecimal.TEN, "R", "R석", "1F 가구역 A열 1번");
    }
}
