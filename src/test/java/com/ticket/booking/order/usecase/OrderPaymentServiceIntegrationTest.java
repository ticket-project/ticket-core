package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.ticket.booking.api.OrderNotConfirmableException;
import com.ticket.booking.api.OrderPaymentApi;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.member.api.SocialIdentity;
import com.ticket.member.api.SocialProvider;

/** 결제 확정 계약(ADR 0025)을 실제 PostgreSQL로 확인한다. 주문은 Redis를 거치지 않고 {@link PendingOrderCreator}로 바로 만든다 — 확정은 DB 선점만 본다. */
@SuppressWarnings("NonAsciiCharacters")
class OrderPaymentServiceIntegrationTest extends BookingE2ETestSupport {
    private static final long FIRST_SEAT = SEAT_IDS.get(0);
    private static final long SECOND_SEAT = SEAT_IDS.get(1);

    @Autowired
    private OrderPaymentApi orderPaymentApi;

    @Autowired
    private PendingOrderCreator pendingOrderCreator;

    @Autowired
    private MemberAccountApi memberAccountApi;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private Clock clock;

    @Test
    void 결제할_주문의_서버_금액과_결제_가능_여부를_준다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT, SECOND_SEAT), inMinutes(10));

        assertThat(orderPaymentApi.findPayableOrder(orderKey, member, now())).hasValueSatisfying(order -> {
            assertThat(order.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2L * SEAT_PRICE));
            assertThat(order.payable()).isTrue();
        });
        assertThat(orderPaymentApi.findPayableOrder(orderKey, memberId(), now()))
                .as("남의 주문은 보이지 않는다")
                .isEmpty();
        assertThat(orderPaymentApi.findPayableOrder(orderKey, member, inMinutes(11)))
                .as("만료 시각이 지나면 청소 전이어도 결제할 수 없다")
                .hasValueSatisfying(order -> assertThat(order.payable()).isFalse());
    }

    @Test
    void 확정하면_주문은_CONFIRMED_좌석은_RESERVED가_된다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT, SECOND_SEAT), inMinutes(10));

        inTransaction(() -> orderPaymentApi.confirmPaidOrder(orderKey, member, now()));

        assertThat(orderStatusOf(orderKey)).isEqualTo("CONFIRMED");
        assertThat(seatStateOf(FIRST_SEAT)).isEqualTo("RESERVED");
        assertThat(seatStateOf(SECOND_SEAT)).isEqualTo("RESERVED");
    }

    @Test
    void 만료_시각이_지난_주문은_확정하지_않는다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT), inMinutes(10));

        assertThatThrownBy(() -> inTransaction(() -> orderPaymentApi.confirmPaidOrder(orderKey, member, inMinutes(10))))
                .isInstanceOf(OrderNotConfirmableException.class);
        assertThat(orderStatusOf(orderKey)).isEqualTo("PENDING");
        assertThat(seatStateOf(FIRST_SEAT)).isEqualTo("AVAILABLE");
    }

    /** Redis 손실 같은 이유로 좌석 하나가 다른 선점으로 넘어갔으면 확정하지 않고, 나머지 좌석도 판매 확정되지 않게 롤백된다. */
    @Test
    void 좌석_하나라도_다른_선점이면_어느_좌석도_확정하지_않는다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT, SECOND_SEAT), inMinutes(10));
        execute(
                "update performance_seats set held_by_hold_key = 'hold-other' where performance_id = ?1 and seat_id = ?2",
                SECOND_SEAT);

        assertThatThrownBy(() -> inTransaction(() -> orderPaymentApi.confirmPaidOrder(orderKey, member, now())))
                .isInstanceOf(OrderNotConfirmableException.class);
        assertThat(orderStatusOf(orderKey)).isEqualTo("PENDING");
        assertThat(seatStateOf(FIRST_SEAT)).isEqualTo("AVAILABLE");
        assertThat(seatStateOf(SECOND_SEAT)).isEqualTo("AVAILABLE");
    }

    @Test
    void 확정된_좌석은_기한이_지나도_다시_선점되지_않는다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT), inMinutes(10));
        inTransaction(() -> orderPaymentApi.confirmPaidOrder(orderKey, member, now()));
        inTransaction(() -> entityManager
                .createNativeQuery(
                        "update performance_seats set held_until = ?3 where performance_id = ?1 and seat_id = ?2")
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, FIRST_SEAT)
                .setParameter(3, now().minusSeconds(1))
                .executeUpdate());

        assertThatThrownBy(() -> create(memberId(), List.of(FIRST_SEAT), inMinutes(10)))
                .as("판매 확정 좌석은 state 조건으로 선점에서 빠진다")
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        assertThat(seatStateOf(FIRST_SEAT)).isEqualTo("RESERVED");
    }

    @Test
    void 트랜잭션_밖에서_부르면_거절한다() {
        final long member = memberId();
        final String orderKey = create(member, List.of(FIRST_SEAT), inMinutes(10));

        assertThatThrownBy(() -> orderPaymentApi.confirmPaidOrder(orderKey, member, now()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private String create(final long memberId, final List<Long> seatIds, final LocalDateTime expiresAt) {
        final Hold hold = new Hold("hold-" + System.nanoTime(), memberId, PERFORMANCE_ID, seatIds, expiresAt);
        return pendingOrderCreator.create(hold).orderKey();
    }

    private void inTransaction(final Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    private void execute(final String sql, final long seatId) {
        inTransaction(() -> entityManager
                .createNativeQuery(sql)
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, seatId)
                .executeUpdate());
    }

    private String orderStatusOf(final String orderKey) {
        return new TransactionTemplate(transactionManager).execute(status -> (String) entityManager
                .createNativeQuery("select status from orders where order_key = ?1")
                .setParameter(1, orderKey)
                .getSingleResult());
    }

    private String seatStateOf(final long seatId) {
        return new TransactionTemplate(transactionManager).execute(status -> (String) entityManager
                .createNativeQuery("select state from performance_seats where performance_id = ?1 and seat_id = ?2")
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, seatId)
                .getSingleResult());
    }

    private long memberId() {
        final String key = "pay-" + System.nanoTime();
        return memberAccountApi
                .resolveSocialAccount(new SocialIdentity(SocialProvider.GOOGLE, key, key + "@test.local", true, "pay"))
                .memberId();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private LocalDateTime inMinutes(final long minutes) {
        return now().plusMinutes(minutes);
    }
}
