package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.show.api.PerformanceSaleSnapshot;

/**
 * 같은 좌석이 두 활성 주문에 들어가는 것을 DB가 거절하는지 실제 PostgreSQL로 확인한다(ADR 0023). Redis hold를 잃은 상황을 흉내 내려고 Redis를 거치지 않고 서로 다른 hold로
 * {@link PendingOrderCreator}를 직접 부른다.
 */
@SuppressWarnings("NonAsciiCharacters")
class SeatLeaseIntegrationTest extends BookingE2ETestSupport {
    private static final long LEASE_PERFORMANCE_ID = 902L;
    private static final AtomicLong MEMBER_IDS = new AtomicLong(910_000L);

    @Autowired
    private PendingOrderCreator pendingOrderCreator;

    @Autowired
    private CancelOrderUseCase cancelOrderUseCase;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    /** 앱과 같은 시계로 시각을 만든다. 시스템 시간대(CI는 UTC)로 만들면 앱 시계(KST)와 9시간 어긋난다. */
    @Autowired
    private Clock clock;

    @Test
    void 활성_주문이_잡은_좌석은_다른_주문이_E6000으로_거절된다() {
        final PerformanceSeat seat = persistSeat();
        create(memberId(), seat, inMinutes(10));

        assertThatThrownBy(() -> create(memberId(), seat, inMinutes(10)))
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        assertThat(countOrdersOf(seat)).isEqualTo(1L);
    }

    /** 앞 주문이 좌석 행을 잡은 채 커밋 전이면 뒤 주문은 기다렸다가, 앞이 커밋하면 조건을 다시 평가해 거절된다. */
    @Test
    void 같은_좌석을_동시에_주문하면_하나만_성공한다() throws Exception {
        final PerformanceSeat seat = persistSeat();

        final CompletableFuture<Throwable> second = new TransactionTemplate(transactionManager).execute(status -> {
            create(memberId(), seat, inMinutes(10));
            final CompletableFuture<Throwable> other = CompletableFuture.supplyAsync(() -> {
                try {
                    create(memberId(), seat, inMinutes(10));
                    return null;
                } catch (final RuntimeException e) {
                    return e;
                }
            });
            // 뒤 주문이 앞 트랜잭션의 행 잠금에 막혀 있는 동안 앞 트랜잭션을 커밋한다. 잠금 전에 커밋돼도 결과는 같다(거절).
            assertThat(other).isNotCompleted();
            sleep();
            return other;
        });

        final Throwable failure = second.get(10, TimeUnit.SECONDS);
        assertThat(failure)
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        assertThat(countOrdersOf(seat)).isEqualTo(1L);
    }

    /** 만료 시각이 지난 주문은 청소 전이라 PENDING이어도 좌석을 막지 않는다. */
    @Test
    void 기한이_지난_임대는_다음_주문이_넘겨받는다() {
        final PerformanceSeat seat = persistSeat();
        create(memberId(), seat, LocalDateTime.now(clock).minusSeconds(1));

        create(memberId(), seat, inMinutes(10));

        assertThat(countOrdersOf(seat)).isEqualTo(2L);
    }

    @Test
    void 취소하면_좌석이_바로_풀린다() {
        final PerformanceSeat seat = persistSeat();
        final long canceler = memberId();
        final String orderKey = create(canceler, seat, inMinutes(10));

        cancelOrderUseCase.execute(new CancelOrderUseCase.Input(orderKey, canceler));

        create(memberId(), seat, inMinutes(10));
        assertThat(countOrdersOf(seat)).isEqualTo(2L);
    }

    private String create(final long memberId, final PerformanceSeat seat, final LocalDateTime expiresAt) {
        final Hold hold = new Hold(
                "lease-" + System.nanoTime(), memberId, LEASE_PERFORMANCE_ID, List.of(seat.getSeatId()), expiresAt);
        return pendingOrderCreator.create(memberId, LEASE_PERFORMANCE_ID, hold, List.of(seat), saleSnapshot(seat));
    }

    private long countOrdersOf(final PerformanceSeat seat) {
        final Number count = new TransactionTemplate(transactionManager).execute(status -> (Number) entityManager
                .createNativeQuery("select count(*) from order_seats where performance_seat_id = ?1")
                .setParameter(1, seat.getId())
                .getSingleResult());
        return count.longValue();
    }

    private static long memberId() {
        return MEMBER_IDS.incrementAndGet();
    }

    private LocalDateTime inMinutes(final long minutes) {
        return LocalDateTime.now(clock).plusMinutes(minutes);
    }

    private static void sleep() {
        try {
            Thread.sleep(300);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private PerformanceSaleSnapshot saleSnapshot(final PerformanceSeat seat) {
        return new PerformanceSaleSnapshot(
                LEASE_PERFORMANCE_ID,
                1L,
                "show-title",
                1L,
                "venue-name",
                LocalDateTime.now().plusDays(1),
                Map.of(seat.getSeatId(), new PerformanceSaleSnapshot.SeatInfo(seat.getSeatId(), 1, "가", "A", "1")),
                Map.of(1L, new PerformanceSaleSnapshot.GradeInfo(1L, "R", "R석", 1, BigDecimal.valueOf(10_000))));
    }

    private PerformanceSeat persistSeat() {
        return new TransactionTemplate(transactionManager).execute(status -> {
            final PerformanceSeat seat = new PerformanceSeat(
                    LEASE_PERFORMANCE_ID,
                    (long) (Math.random() * 1_000_000_000L),
                    1L,
                    PerformanceSeatState.AVAILABLE,
                    BigDecimal.valueOf(10_000));
            entityManager.persist(seat);
            entityManager.flush();
            return seat;
        });
    }
}
