package com.ticket.booking.order.usecase;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;

import lombok.RequiredArgsConstructor;

/**
 * 커밋 뒤 후속 처리가 쓸 주문 정보를 짧은 읽기 트랜잭션에서 값으로 완성한다.
 *
 * <p>별도 component인 이유는 self-invocation을 피하기 위해서다 — 같은 클래스 안에서 부르면 {@code @Transactional} proxy가 적용되지 않아, 트랜잭션 없이 실행되는
 * listener에서 좌석 컬렉션을 읽다가 lazy 초기화에 실패한다.
 */
@Component
@RequiredArgsConstructor
public class OrderHoldSnapshotReader {
    private final OrderRepository orderRepository;

    /**
     * 주문 여러 건을 한 번에 읽는다. 주문은 IN 조회 한 번, 좌석은 {@code Order.orderSeats}의 {@code @BatchSize}로 IN 조회 한 번이다. 없는 주문은 결과에서 빠진다.
     * 취소 후처리는 한 건짜리 목록으로 부른다.
     */
    @Transactional(readOnly = true)
    public List<OrderHoldSnapshot> readAll(final List<Long> orderIds) {
        return orderRepository.findAllById(orderIds).stream()
                .map(OrderHoldSnapshotReader::snapshotOf)
                .toList();
    }

    private static OrderHoldSnapshot snapshotOf(final Order order) {
        return new OrderHoldSnapshot(
                order.getPerformanceId(),
                order.getHoldKey(),
                order.getOrderSeats().stream()
                        .map(seat -> new OrderHoldSnapshot.Seat(seat.getPerformanceSeatId(), seat.getSeatId()))
                        .toList());
    }
}
