package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.order.usecase.PendingOrderCreator.CreatedOrder;
import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.member.api.SocialIdentity;
import com.ticket.member.api.SocialProvider;

/**
 * 같은 좌석이 두 활성 주문에 들어가는 것을 DB가 거절하는지 실제 PostgreSQL로 확인한다(ADR 0023). Redis hold를 잃은 상황을 흉내 내려고 Redis를 거치지 않고 서로 다른 hold로
 * {@link PendingOrderCreator}를 직접 부른다. 좌석·등급·표시값은 E2E fixture 회차를 쓰고, 회원은 테스트마다 새로 만든다(회원 확인도 같은 트랜잭션에서 하므로).
 */
@SuppressWarnings("NonAsciiCharacters")
class SeatHoldIntegrationTest extends BookingE2ETestSupport {
    private static final long SEAT_ID = SEAT_IDS.getFirst();

    @Autowired
    private PendingOrderCreator pendingOrderCreator;

    @Autowired
    private CancelOrderUseCase cancelOrderUseCase;

    @Autowired
    private MemberAccountApi memberAccountApi;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    /** 앱과 같은 시계로 시각을 만든다. 시스템 시간대(CI는 UTC)로 만들면 앱 시계(KST)와 9시간 어긋난다. */
    @Autowired
    private Clock clock;

    /**
     * 선점 UPDATE가 RETURNING으로 돌려준 판매 좌석 id·단가가 그대로 주문 좌석이 된다(2026-11-20 D6). 커밋 뒤 Redis 선점 표시(ADR 0026)에도 같은 판매 좌석 id를
     * 넘긴다.
     */
    @Test
    void 선점이_돌려준_판매_좌석과_단가로_주문_좌석을_만든다() {
        final CreatedOrder created = create(memberId(), SEAT_ID, inMinutes(10));

        assertThat(created.seats()).containsExactly(new CreatedOrder.Seat(performanceSeatId(SEAT_ID), SEAT_ID));
        assertThat(orderSeatPerformanceSeatIdOf(created.orderKey())).isEqualTo(performanceSeatId(SEAT_ID));
        assertThat(orderSeatPriceOf(created.orderKey())).isEqualByComparingTo(BigDecimal.valueOf(SEAT_PRICE));
        assertThat(holdKeyOnSeatOf(SEAT_ID)).startsWith("hold-");
    }

    @Test
    void 이_회차의_좌석이_아니면_선점하지_못해_E6000으로_거절된다() {
        assertThatThrownBy(() -> create(memberId(), ID_BASE + 999, inMinutes(10)))
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
    }

    @Test
    void 활성_주문이_잡은_좌석은_다른_주문이_E6000으로_거절된다() {
        create(memberId(), SEAT_ID, inMinutes(10));

        assertThatThrownBy(() -> create(memberId(), SEAT_ID, inMinutes(10)))
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        assertThat(countOrdersOf(SEAT_ID)).isEqualTo(1L);
    }

    /** 앞 주문이 좌석 행을 잡은 채 커밋 전이면 뒤 주문은 기다렸다가, 앞이 커밋하면 조건을 다시 평가해 거절된다. */
    @Test
    void 같은_좌석을_동시에_주문하면_하나만_성공한다() throws Exception {
        final long first = memberId();
        final long second = memberId();

        final CompletableFuture<Throwable> other = new TransactionTemplate(transactionManager).execute(status -> {
            create(first, SEAT_ID, inMinutes(10));
            final CompletableFuture<Throwable> future = CompletableFuture.supplyAsync(() -> {
                try {
                    create(second, SEAT_ID, inMinutes(10));
                    return null;
                } catch (final RuntimeException e) {
                    return e;
                }
            });
            // 뒤 주문이 앞 트랜잭션의 행 잠금에 막혀 있는 동안 앞 트랜잭션을 커밋한다. 잠금 전에 커밋돼도 결과는 같다(거절).
            assertThat(future).isNotCompleted();
            sleep();
            return future;
        });

        final Throwable failure = other.get(10, TimeUnit.SECONDS);
        assertThat(failure)
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        assertThat(countOrdersOf(SEAT_ID)).isEqualTo(1L);
    }

    /** 만료 시각이 지난 주문은 청소 전이라 PENDING이어도 좌석을 막지 않는다. */
    @Test
    void 기한이_지난_선점은_다음_주문이_넘겨받는다() {
        create(memberId(), SEAT_ID, LocalDateTime.now(clock).minusSeconds(1));

        create(memberId(), SEAT_ID, inMinutes(10));

        assertThat(countOrdersOf(SEAT_ID)).isEqualTo(2L);
    }

    @Test
    void 취소하면_좌석이_바로_풀린다() {
        final long canceler = memberId();
        final String orderKey = create(canceler, SEAT_ID, inMinutes(10)).orderKey();

        cancelOrderUseCase.execute(new OrderKeyInput(orderKey, canceler));

        create(memberId(), SEAT_ID, inMinutes(10));
        assertThat(countOrdersOf(SEAT_ID)).isEqualTo(2L);
    }

    private CreatedOrder create(final long memberId, final long seatId, final LocalDateTime expiresAt) {
        final Hold hold = new Hold("hold-" + System.nanoTime(), memberId, PERFORMANCE_ID, List.of(seatId), expiresAt);
        return pendingOrderCreator.create(hold);
    }

    private long countOrdersOf(final long seatId) {
        return number(
                        "select count(*) from order_seats os join performance_seats ps on ps.id = os.performance_seat_id "
                                + "where ps.performance_id = ?1 and ps.seat_id = ?2",
                        seatId)
                .longValue();
    }

    private long performanceSeatId(final long seatId) {
        return number("select id from performance_seats where performance_id = ?1 and seat_id = ?2", seatId)
                .longValue();
    }

    private long orderSeatPerformanceSeatIdOf(final String orderKey) {
        return new TransactionTemplate(transactionManager)
                .execute(status -> (Number) entityManager
                        .createNativeQuery(
                                "select os.performance_seat_id from order_seats os join orders o on o.id = os.order_id "
                                        + "where o.order_key = ?1")
                        .setParameter(1, orderKey)
                        .getSingleResult())
                .longValue();
    }

    private BigDecimal orderSeatPriceOf(final String orderKey) {
        return new TransactionTemplate(transactionManager).execute(status -> (BigDecimal) entityManager
                .createNativeQuery("select os.price from order_seats os join orders o on o.id = os.order_id "
                        + "where o.order_key = ?1")
                .setParameter(1, orderKey)
                .getSingleResult());
    }

    private String holdKeyOnSeatOf(final long seatId) {
        return new TransactionTemplate(transactionManager).execute(status -> (String) entityManager
                .createNativeQuery("select held_by_hold_key from performance_seats where performance_id = ?1 "
                        + "and seat_id = ?2")
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, seatId)
                .getSingleResult());
    }

    private Number number(final String sql, final long seatId) {
        return new TransactionTemplate(transactionManager).execute(status -> (Number) entityManager
                .createNativeQuery(sql)
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, seatId)
                .getSingleResult());
    }

    private long memberId() {
        final String key = "hold-" + System.nanoTime();
        return memberAccountApi
                .resolveSocialAccount(new SocialIdentity(SocialProvider.GOOGLE, key, key + "@test.local", true, "hold"))
                .memberId();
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
}
