package com.ticket.booking.event;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

import com.ticket.booking.OrderCreated;
import com.ticket.booking.OrderTerminated;
import com.ticket.booking.OrdersExpired;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.order.usecase.OrderHoldSnapshot;
import com.ticket.booking.order.usecase.OrderHoldSnapshotReader;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 주문 종료 후속 처리(Redis 선점 해제, WebSocket 발행)를 맡는 listener다. 취소는 주문마다 {@link OrderTerminated}, 만료는 청소 묶음마다
 * {@link OrdersExpired}로 온다(2026-11-18). 주문 생성은 {@link OrderCreated}를 발행하지 않고 요청 스레드가 커밋 뒤 선점 표시를 쓴다(ADR 0026).
 * {@link OrderCreated} listener는 롤링 배포 중 앞 버전 서버가 남긴 publication과 그 실패 재처리분을 비우려고만 남아 있다.
 *
 * <p>Spring Modulith의 JPA event publication registry가 커밋 뒤 최소 한 번 전달을 보장한다. 여기서 실패를 catch-and-log로 삼키지 않고 그대로 던져
 * registry가 FAILED로 기록하게 하고, {@code com.ticket.shared.config.EventPublicationMaintenance}가 재시도한다.
 *
 * <p>{@link OrderCreated}는 이벤트에 담긴 회차·좌석·선점 기한만으로 표시하고 주문을 다시 읽지 않는다. 표시는 DB 선점 기한에 풀리므로, 재처리가 늦거나 그사이 주문이 취소돼도 기한을 넘겨
 * 남지 않는다(취소와 겹친 드문 경우는 기한까지 점유로 보인다, ADR 0025). {@link OrderTerminated}는 {@code orderId}로 저장된 order를 다시 읽는다. 해제와 "비었는가"
 * 확인·RELEASED 발행은 저장소 스크립트 하나가 한다 — 뒤늦은 해제 알림이 다른 사용자의 선택 뒤에 끼어들지 않는다. 이벤트가 재전달되면 해제도 다시 하지만,
 * {@link HoldStore#release}는 좌석에 아직 이 holdKey가 남아 있을 때만 지우므로 그사이 다른 사용자가 잡은 선점을 건드리지 않는다.
 *
 * <p><b>listener 자체는 DB 트랜잭션을 열지 않는다({@code propagation = NOT_SUPPORTED}).</b> DB는 {@link OrderHoldSnapshotReader}의 짧은
 * 읽기 트랜잭션에서만 읽고, Redis·WebSocket 작업은 그 밖에서 한다. 외부 지연이 connection 점유가 되지 않게 하려는 것이다.
 *
 * <p>트랜잭션을 열지 않아도 publication 계약은 그대로다 — 발행·완료·실패 기록은 Modulith registry가 자기 트랜잭션에서 수행하고, 여기서 던진 예외는 FAILED로 남아 재처리된다. 이
 * listener는 예외를 삼키지 않는다.
 *
 * <p><b>listener id는 명시해 고정한다.</b> Spring의 기본 listener id는 {@code <선언 클래스 FQCN>.<메서드>(<파라미터 타입>)}라 클래스를 옮기면 바뀌고, 바뀌면
 * EVENT_PUBLICATION에 남은 미완료 publication이 매칭되지 않아 재처리도 완료 처리도 되지 않는다. 값의 이유는 아래 상수에 있고
 * {@code BookingEventListenerIdContractTest}가 고정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class BookingEventListeners {
    /**
     * 이 클래스가 {@code com.ticket.booking.application}에 있던 시절의 기본 listener id다. 저장된 publication과 맞추기 위한 호환성 값이라 현재
     * package로 고치지 않는다(package 경로 일괄 치환에서도 뺀다).
     */
    static final String ORDER_TERMINATED_LISTENER_ID =
            "com.ticket.booking.application.BookingEventListeners.on(com.ticket.booking.OrderTerminated)";

    /**
     * 주문 생성 listener의 id다. 2026-11-06 전에 쓰던 값 그대로다 — 이벤트 클래스가 {@code OrderStarted}에서 {@code OrderCreated}로 바뀌기 전의 기본
     * id라 파라미터 타입 자리에 옛 이름이 남아 있다. 저장된 publication과 맞추기 위한 호환성 값이라 고치지 않는다.
     */
    static final String ORDER_CREATED_LISTENER_ID =
            "com.ticket.booking.application.BookingEventListeners.on(com.ticket.booking.OrderStarted)";

    /** 만료 묶음 listener의 id다. 기본 id와 같지만 클래스를 옮겨도 저장된 publication과 맞도록 명시해 고정한다. */
    static final String ORDERS_EXPIRED_LISTENER_ID =
            "com.ticket.booking.event.BookingEventListeners.on(com.ticket.booking.OrdersExpired)";

    private final OrderHoldSnapshotReader orderHoldSnapshotReader;
    private final HoldStore holdStore;
    private final Clock clock;

    /**
     * 남은 {@link OrderCreated} publication의 주문 좌석을 선점으로 표시한다(선점 키·점유 인덱스, 본인 선택 정리, HELD 발행). 실패하면 던져 publication을
     * FAILED로 남긴다 — 재처리는 같은 값을 다시 쓴다. 선점 기한이 없는 2026-11-06 전 publication과 기한이 이미 지난 주문은 표시하지 않는다.
     *
     * <p>새 publication은 생기지 않는다(ADR 0026). 미완료 {@code OrderCreated} publication이 남지 않은 것을 확인한 뒤 이 메서드와
     * {@link OrderCreated}, {@link #ORDER_CREATED_LISTENER_ID}를 함께 지운다.
     */
    @ApplicationModuleListener(id = ORDER_CREATED_LISTENER_ID, propagation = Propagation.NOT_SUPPORTED)
    void on(final OrderCreated event) {
        final Long performanceId = event.performanceId();
        if (performanceId == null || event.holdExpiresAt() == null) {
            log.debug("선점 기한이 없는 옛 주문 생성 이벤트라 표시하지 않습니다. orderId={}", event.orderId());
            return;
        }
        final LocalDateTime now = LocalDateTime.now(clock);
        final List<SeatStatusEvent> held = event.seatIds().stream()
                .map(seatId -> new SeatStatusEvent(
                        performanceId,
                        event.performanceSeatIdBySeatId().get(seatId),
                        seatId,
                        SeatStatusAction.HELD,
                        now))
                .toList();
        if (!holdStore.markHeld(performanceId, event.holdKey(), event.memberId(), event.holdExpiresAt(), held)) {
            log.debug("선점 기한이 지나 표시하지 않습니다. orderId={}, holdKey={}", event.orderId(), event.holdKey());
        }
    }

    @ApplicationModuleListener(id = ORDER_TERMINATED_LISTENER_ID, propagation = Propagation.NOT_SUPPORTED)
    void on(final OrderTerminated event) {
        final LocalDateTime now = LocalDateTime.now(clock);
        orderHoldSnapshotReader.readAll(List.of(event.orderId())).forEach(snapshot -> release(snapshot, now));
    }

    /**
     * 만료 묶음의 주문을 한 번에 읽어 주문마다 hold를 해제한다. 한 주문의 해제가 실패해도 나머지를 끝까지 처리한 뒤 첫 예외를 던진다 — publication은 FAILED로 남아 묶음 전체를 다시
     * 처리하고, 해제는 compare-and-delete라 이미 끝난 주문을 다시 해도 결과가 같다.
     */
    @ApplicationModuleListener(id = ORDERS_EXPIRED_LISTENER_ID, propagation = Propagation.NOT_SUPPORTED)
    void on(final OrdersExpired event) {
        final LocalDateTime now = LocalDateTime.now(clock);
        RuntimeException failure = null;
        for (final OrderHoldSnapshot snapshot : orderHoldSnapshotReader.readAll(event.orderIds())) {
            try {
                release(snapshot, now);
            } catch (final RuntimeException e) {
                log.warn("만료 주문의 hold 해제에 실패했습니다. holdKey={}", snapshot.holdKey(), e);
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void release(final OrderHoldSnapshot snapshot, final LocalDateTime now) {
        holdStore.release(
                snapshot.performanceId(),
                snapshot.holdKey(),
                snapshot.seats().stream()
                        .map(seat -> new SeatStatusEvent(
                                snapshot.performanceId(),
                                seat.performanceSeatId(),
                                seat.seatId(),
                                SeatStatusAction.RELEASED,
                                now))
                        .toList());
    }
}
