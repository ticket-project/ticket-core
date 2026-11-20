package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.OrdersExpired;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;

import lombok.RequiredArgsConstructor;

/**
 * 만료 주문을 잠가 {@code EXPIRED}로 바꾼다. 평소에는 {@link #expireBatch}로 최대 {@value #BATCH_SIZE}건을 트랜잭션 하나에서 처리하고, 묶음이 실패하면 청소가
 * {@link #expireNext}로 같은 범위를 한 건씩 다시 처리한다 — 한 주문의 실패가 다른 주문의 만료를 막지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ExpireOrderUseCase {
    /**
     * 묶음 하나에서 잠그는 최대 주문 수다. {@code Order.orderSeats}의 {@code @BatchSize}, {@code hibernate.jdbc.batch_size}와 같은 값이다.
     */
    public static final int BATCH_SIZE = 100;

    private final OrderRepository orderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * 다른 인스턴스가 잠그지 않은 만료 주문을 id 순으로 최대 {@value #BATCH_SIZE}건 잠가 모두 {@code EXPIRED}로 바꾸고, 후처리 이벤트 {@code OrdersExpired}
     * 하나와 함께 한 번에 커밋한다. 결과가 {@value #BATCH_SIZE}건보다 적으면 이번 순회에서 더 잡을 주문이 없다.
     *
     * <p>한 건이라도 실패하면(커밋 실패 포함) 묶음 전체가 롤백되고 예외가 그대로 나간다. 어느 주문 때문인지는 모르므로 호출자가 {@link #expireNext}로 다시 처리한다.
     */
    @Transactional
    public List<ExpiredOrder> expireBatch(final LocalDateTime now, final long afterOrderId) {
        final List<Order> orders = orderRepository.findExpirableForUpdateSkipLocked(now, afterOrderId, BATCH_SIZE);
        if (!orders.isEmpty()) {
            expireAll(orders, now);
        }
        return orders.stream().map(ExpireOrderUseCase::expired).toList();
    }

    /**
     * 다른 인스턴스가 잠그지 않은 만료 주문 하나를 잠가 {@code EXPIRED}로 바꾸고 그 id와 만료 시각을 돌려준다. 더 없으면 빈 값이다.
     *
     * <p>커밋 전에 {@code flush}해서 주문 UPDATE와 {@code event_publication} INSERT의 실패(예: {@code serialized_event} 길이 초과)도 주문
     * id를 아는 여기서 낸다. 그래야 커밋에서 실패하는 주문 하나가 청소를 멈추지 않는다.
     *
     * @throws OrderExpirationFailedException 잠근 주문의 만료가 실패했다. 트랜잭션은 롤백되고, 호출자는 실린 id로 커서를 넘긴다
     */
    @Transactional
    public Optional<ExpiredOrder> expireNext(final LocalDateTime now, final long afterOrderId) {
        final Optional<Order> next = orderRepository.findExpirableForUpdateSkipLocked(now, afterOrderId, 1).stream()
                .findFirst();
        next.ifPresent(order -> {
            try {
                expireAll(List.of(order), now);
                orderRepository.flush();
            } catch (final RuntimeException e) {
                throw new OrderExpirationFailedException(order.getId(), e);
            }
        });
        return next.map(ExpireOrderUseCase::expired);
    }

    /**
     * 주문들을 만료하고 {@link OrdersExpired} 하나를 발행한다. 취소와 달리 주문마다 {@code OrderTerminated}를 내지 않는다 — 후처리가 묶음당 한 번 돌게 하려는
     * 것이다(docs/plans/order-expiration-batch.md D4). 만료된 주문의 좌석 선점은 기한이 이미 지났으므로 풀 것이 없다.
     */
    private void expireAll(final List<Order> orders, final LocalDateTime now) {
        orders.forEach(order -> order.expire(now));
        eventPublisher.publishEvent(new OrdersExpired(
                UUID.randomUUID(),
                OrdersExpired.SCHEMA_VERSION,
                orders.stream().map(Order::getId).toList(),
                now.atZone(clock.getZone()).toInstant()));
    }

    private static ExpiredOrder expired(final Order order) {
        return new ExpiredOrder(order.getId(), order.getExpiresAt());
    }

    /** 만료시킨 주문. 청소가 커서로 쓰는 id와, 만료 시각 뒤 얼마 만에 처리했는지 재는 만료 시각이다. */
    public record ExpiredOrder(long orderId, LocalDateTime expiresAt) {}

    /** 잠근 주문의 만료가 실패했다. 청소가 이 주문을 지나 뒤의 주문으로 넘어가도록 id를 싣는다. */
    public static final class OrderExpirationFailedException extends RuntimeException {
        private final long orderId;

        OrderExpirationFailedException(final long orderId, final RuntimeException cause) {
            super("주문 만료에 실패했습니다. orderId=" + orderId, cause);
            this.orderId = orderId;
        }

        public long orderId() {
            return orderId;
        }
    }
}
