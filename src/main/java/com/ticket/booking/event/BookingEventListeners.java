package com.ticket.booking.event;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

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
 * 주문 종료 후속 처리(Redis hold 해제, WebSocket 발행)를 맡는 listener다. 취소는 주문마다 {@link OrderTerminated}, 만료는 청소 묶음마다
 * {@link OrdersExpired}로 온다(2026-11-18). 주문 생성 후처리는 이벤트 없이 커밋 뒤 {@code CreateOrderUseCase}가 바로 한다(2026-11-06).
 *
 * <p>Spring Modulith의 JPA event publication registry가 커밋 뒤 최소 한 번 전달을 보장한다. 여기서 실패를 catch-and-log로 삼키지 않고 그대로 던져
 * registry가 FAILED로 기록하게 하고, {@code com.ticket.shared.config.EventPublicationMaintenance}가 재시도한다.
 *
 * <p>{@link OrderTerminated}는 {@code orderId}로 저장된 order를 다시 읽는다. 해제와 "비었는가" 확인·RELEASED 발행은 저장소 스크립트 하나가 한다 — 좌석 락 없이도
 * 뒤늦은 해제 알림이 다른 사용자의 선택 뒤에 끼어들지 않는다. 이벤트가 재전달되면 해제도 다시 하지만, {@link HoldStore#release}는 좌석에 아직 이 holdKey가 남아 있을 때만 지우므로
 * 그사이 다른 사용자가 잡은 선점을 건드리지 않는다.
 *
 * <p><b>listener 자체는 DB 트랜잭션을 열지 않는다({@code propagation = NOT_SUPPORTED}).</b> 기본값인 {@code REQUIRES_NEW}에서는 Redis 락
 * 대기·Redis 접근·WebSocket 발행이 모두 하나의 booking 트랜잭션 안에서 실행돼 외부 지연이 그대로 connection 점유가 됐다. 지금은 DB를 읽어야 할 때만
 * {@link OrderHoldSnapshotReader}의 짧은 읽기 트랜잭션에서 값으로 완성한 뒤 그 밖에서 외부 작업을 한다.
 *
 * <p>트랜잭션을 열지 않아도 publication 계약은 그대로다 — 발행·완료·실패 기록은 Modulith registry가 자기 트랜잭션에서 수행하고, 여기서 던진 예외는 FAILED로 남아 재처리된다. 이
 * listener는 예외를 삼키지 않는다.
 *
 * <p><b>listener id는 옛 package 경로를 그대로 유지한다.</b> Spring의 기본 listener id는 {@code <선언 클래스 FQCN>.<메서드>(<파라미터 타입>)}(Spring
 * Framework {@code ApplicationListenerMethodAdapter#getDefaultListenerId})라, 이 클래스가
 * {@code com.ticket.booking.application}에서 {@code com.ticket.booking.order.application}으로 옮겨졌다가 다시 돌아왔다. 어느 쪽이든
 * package가 바뀌면 id가 바뀐다. id가 바뀌면 EVENT_PUBLICATION에 남아 있는 미완료 publication이 어떤 listener의 것인지 매칭되지 않아 재처리도 완료 처리도 되지 않는다.
 * 그래서 {@code id}를 옛 값으로 명시해 고정한다 — 아래 문자열의 {@code booking.application}은 현재 package가 아니라 <b>호환성 식별자</b>이므로 package 경로 일괄
 * 치환 대상에서 제외한다. {@code BookingEventListenerIdContractTest}가 이 값을 고정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class BookingEventListeners {
    /**
     * 이 클래스가 {@code com.ticket.booking.application}에 있던 시절의 기본 listener id다. 저장된 publication과 맞추기 위한 호환성 값이라 현재
     * package로 고치지 않는다.
     */
    static final String ORDER_TERMINATED_LISTENER_ID =
            "com.ticket.booking.application.BookingEventListeners.on(com.ticket.booking.OrderTerminated)";

    /** 만료 묶음 listener의 id다. 기본 id와 같지만 클래스를 옮겨도 저장된 publication과 맞도록 명시해 고정한다. */
    static final String ORDERS_EXPIRED_LISTENER_ID =
            "com.ticket.booking.event.BookingEventListeners.on(com.ticket.booking.OrdersExpired)";

    private final OrderHoldSnapshotReader orderHoldSnapshotReader;
    private final HoldStore holdStore;
    private final Clock clock;

    @ApplicationModuleListener(id = ORDER_TERMINATED_LISTENER_ID, propagation = Propagation.NOT_SUPPORTED)
    void on(final OrderTerminated event) {
        final OrderHoldSnapshot snapshot =
                orderHoldSnapshotReader.read(event.orderId()).orElse(null);
        if (snapshot == null) {
            log.debug("hold 해제 후처리를 건너뜁니다. 주문을 찾을 수 없습니다. orderId={}", event.orderId());
            return;
        }
        release(snapshot, event.holdKey(), LocalDateTime.now(clock));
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
                release(snapshot, snapshot.holdKey(), now);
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

    private void release(final OrderHoldSnapshot snapshot, final String holdKey, final LocalDateTime now) {
        holdStore.release(
                snapshot.performanceId(),
                holdKey,
                snapshot.seatIds().stream()
                        .map(seatId -> new SeatStatusEvent(
                                snapshot.performanceId(),
                                snapshot.performanceSeatIdBySeatId().get(seatId),
                                seatId,
                                SeatStatusAction.RELEASED,
                                now))
                        .toList());
    }
}
