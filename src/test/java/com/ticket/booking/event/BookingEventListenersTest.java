package com.ticket.booking.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.annotation.Propagation;

import com.ticket.booking.OrderCreated;
import com.ticket.booking.OrderTerminated;
import com.ticket.booking.OrdersExpired;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.order.usecase.OrderHoldSnapshot;
import com.ticket.booking.order.usecase.OrderHoldSnapshotReader;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;

/**
 * listener 멱등성과 stale-event 방어를 고정한다.
 *
 * <p>{@code OrderCreated}는 이벤트에 담긴 값만으로 선점 표시 입력을 만든다(주문을 다시 읽지 않는다, ADR 0025). 기한 처리와 멱등성은 저장소 스크립트
 * (RedissonHoldStoreIntegrationTest)가 고정한다.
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
    void 세_listener_모두_자기_DB_트랜잭션을_열지_않는다() throws NoSuchMethodException {
        for (final Class<?> eventType : List.of(OrderCreated.class, OrderTerminated.class, OrdersExpired.class)) {
            assertThat(BookingEventListeners.class
                            .getDeclaredMethod("on", eventType)
                            .getAnnotation(ApplicationModuleListener.class)
                            .propagation())
                    .as(eventType.getSimpleName())
                    .isEqualTo(Propagation.NOT_SUPPORTED);
        }
    }

    @Test
    void OrderCreated는_이벤트의_좌석과_선점_기한으로_선점을_표시하고_주문을_다시_읽지_않는다() {
        final Instant expiresAt = Instant.parse("2026-03-15T01:10:00Z");
        when(holdStore.markHeld(
                        200L, "hold-key", 20L, expiresAt, List.of(held(200L, 501L, 42L), held(200L, 502L, 43L))))
                .thenReturn(true);

        listeners.on(orderCreated(OrderCreated.SCHEMA_VERSION, 200L, expiresAt));

        verify(holdStore)
                .markHeld(200L, "hold-key", 20L, expiresAt, List.of(held(200L, 501L, 42L), held(200L, 502L, 43L)));
        verifyNoInteractions(orderHoldSnapshotReader);
    }

    /** 2026-11-06 전에 저장된 publication(schema 1·2)은 선점 기한이 없다. 그 주문은 이미 끝났으므로 표시하지 않는다. */
    @Test
    void 선점_기한이_없는_옛_OrderCreated는_표시하지_않는다() {
        listeners.on(orderCreated(2, 200L, null));

        verifyNoInteractions(holdStore, orderHoldSnapshotReader);
    }

    /** 표시가 실패하면 그대로 던진다. publication이 FAILED로 남아 재처리된다. */
    @Test
    void OrderCreated_표시가_실패하면_예외를_던진다() {
        final Instant expiresAt = Instant.parse("2026-03-15T01:10:00Z");
        when(holdStore.markHeld(
                        200L, "hold-key", 20L, expiresAt, List.of(held(200L, 501L, 42L), held(200L, 502L, 43L))))
                .thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> listeners.on(orderCreated(OrderCreated.SCHEMA_VERSION, 200L, expiresAt)))
                .hasMessage("redis down");
    }

    @Test
    void OrderTerminated_주문이_없으면_아무_후처리도_하지_않는다() {
        when(orderHoldSnapshotReader.readAll(List.of(11L))).thenReturn(List.of());

        listeners.on(orderTerminated(11L, "hold-key"));

        verifyNoInteractions(holdStore);
    }

    @Test
    void OrderTerminated는_현재_DB_상태로_해제_입력을_만들어_hold를_해제한다() {
        when(orderHoldSnapshotReader.readAll(List.of(11L))).thenReturn(List.of(snapshot(200L, "hold-key", 501L, 42L)));

        listeners.on(orderTerminated(11L, "hold-key"));

        // 좌석마다 performanceSeatId를 실은 RELEASED를 해제 스크립트에 넘긴다.
        verify(holdStore).release(200L, "hold-key", List.of(released(200L, 501L, 42L)));
    }

    /** 만료 묶음은 이벤트에 hold key가 없다. DB에서 읽은 주문의 hold key로 주문마다 해제한다. */
    @Test
    void OrdersExpired는_묶음의_주문을_한_번에_읽어_주문마다_hold를_해제한다() {
        when(orderHoldSnapshotReader.readAll(List.of(11L, 12L)))
                .thenReturn(List.of(snapshot(200L, "hold-1", 501L, 42L), snapshot(201L, "hold-2", 601L, 52L)));

        listeners.on(ordersExpired(11L, 12L));

        verify(holdStore).release(200L, "hold-1", List.of(released(200L, 501L, 42L)));
        verify(holdStore).release(201L, "hold-2", List.of(released(201L, 601L, 52L)));
    }

    /** 한 주문의 해제가 실패해도 나머지는 해제한다. 예외는 마지막에 던져 publication이 FAILED로 남고 묶음 전체가 다시 처리된다. */
    @Test
    void OrdersExpired는_한_주문이_실패해도_나머지를_해제하고_실패를_던진다() {
        when(orderHoldSnapshotReader.readAll(List.of(11L, 12L)))
                .thenReturn(List.of(snapshot(200L, "hold-1", 501L, 42L), snapshot(201L, "hold-2", 601L, 52L)));
        doThrow(new IllegalStateException("redis down"))
                .when(holdStore)
                .release(200L, "hold-1", List.of(released(200L, 501L, 42L)));

        assertThatThrownBy(() -> listeners.on(ordersExpired(11L, 12L))).hasMessage("redis down");
        verify(holdStore).release(201L, "hold-2", List.of(released(201L, 601L, 52L)));
    }

    private SeatStatusEvent held(final long performanceId, final long performanceSeatId, final long seatId) {
        return new SeatStatusEvent(
                performanceId, performanceSeatId, seatId, SeatStatusAction.HELD, LocalDateTime.now(clock));
    }

    /** 좌석 번호순 42·43과 각 판매 좌석 501·502를 담은 주문 생성 이벤트. */
    private static OrderCreated orderCreated(
            final int schemaVersion, final long performanceId, final @Nullable Instant holdExpiresAt) {
        return new OrderCreated(
                UUID.randomUUID(),
                schemaVersion,
                11L,
                20L,
                "hold-key",
                Set.of(501L, 502L),
                Instant.parse("2026-03-15T01:00:00Z"),
                performanceId,
                List.of(42L, 43L),
                Map.of(42L, 501L, 43L, 502L),
                holdExpiresAt);
    }

    private SeatStatusEvent released(final long performanceId, final long performanceSeatId, final long seatId) {
        return new SeatStatusEvent(
                performanceId, performanceSeatId, seatId, SeatStatusAction.RELEASED, LocalDateTime.now(clock));
    }

    private OrdersExpired ordersExpired(final Long... orderIds) {
        return new OrdersExpired(UUID.randomUUID(), OrdersExpired.SCHEMA_VERSION, List.of(orderIds), Instant.now());
    }

    /** listener는 entity가 아니라 짧은 읽기 트랜잭션에서 완성된 값을 받는다. */
    private static OrderHoldSnapshot snapshot(
            final long performanceId, final String holdKey, final long performanceSeatId, final long seatId) {
        return new OrderHoldSnapshot(
                performanceId, holdKey, List.of(new OrderHoldSnapshot.Seat(performanceSeatId, seatId)));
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
}
