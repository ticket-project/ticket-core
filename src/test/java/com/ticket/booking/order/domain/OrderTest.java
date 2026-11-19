package com.ticket.booking.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

@SuppressWarnings("NonAsciiCharacters")
class OrderTest {
    @Test
    void 주문을_생성하면_pending_상태로_초기화된다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 30);

        Order order = createOrder(expiresAt);

        assertThat(order.getMemberId()).isEqualTo(1L);
        assertThat(order.getPerformanceId()).isEqualTo(10L);
        assertThat(order.getOrderKey()).isEqualTo("order-key");
        assertThat(order.getHoldKey()).isEqualTo("hold-key");
        assertThat(order.getStatus()).isEqualTo(OrderState.PENDING);
        // 총액은 좌석을 추가하면서 누적된다. 좌석이 없는 시점의 주문은 0원이다.
        assertThat(order.getTotalAmount()).isEqualByComparingTo("0");
        assertThat(order.getExpiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void pending_주문은_확정할_수_있다() {
        LocalDateTime now = LocalDateTime.of(2026, 3, 15, 12, 0);
        Order order = createOrder(now.plusMinutes(10));

        order.confirm(now);

        assertThat(order.getStatus()).isEqualTo(OrderState.CONFIRMED);
        assertThat(order.getConfirmedAt()).isEqualTo(now);
    }

    /** 만료 시각이 지난 주문의 좌석은 이미 다른 주문이 잡았을 수 있다. 결제 확정은 만료 시각 전에만 된다. */
    @Test
    void 만료시각이_지난_주문은_확정할_수_없다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 0);
        Order order = createOrder(expiresAt);

        assertThatThrownBy(() -> order.confirm(expiresAt))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("만료된 주문은 확정할 수 없습니다");
        assertThat(order.getStatus()).isEqualTo(OrderState.PENDING);
    }

    @Test
    void pending_주문은_만료시각이_지나면_만료할_수_있다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 0);
        LocalDateTime now = expiresAt.plusMinutes(1);
        Order order = createOrder(expiresAt);

        order.expire(now);

        assertThat(order.getStatus()).isEqualTo(OrderState.EXPIRED);
        assertThat(order.getExpiredAt()).isEqualTo(now);
    }

    @Test
    void pending_주문은_취소할_수_있다() {
        LocalDateTime now = LocalDateTime.of(2026, 3, 15, 12, 0);
        Order order = createOrder(now.plusMinutes(10));

        order.cancel(now);

        assertThat(order.getStatus()).isEqualTo(OrderState.CANCELED);
        assertThat(order.getCanceledAt()).isEqualTo(now);
    }

    @Test
    void pending이_아닌_주문은_다시_전이할_수_없다() {
        Order order = createOrder(LocalDateTime.of(2026, 3, 15, 12, 30));
        order.confirm(LocalDateTime.of(2026, 3, 15, 12, 0));

        assertThatThrownBy(() -> order.cancel(LocalDateTime.of(2026, 3, 15, 12, 5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("currentStatus=CONFIRMED");
    }

    /** 만료는 시각으로만 정해진다 — 만료 경로로 불렸다는 사실만으로는 아직 유효한 주문을 EXPIRED로 바꿀 수 없다. */
    @Test
    void 만료시각_전에는_만료할_수_없다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 30);
        Order order = createOrder(expiresAt);

        assertThatThrownBy(() -> order.expire(expiresAt.minusSeconds(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("만료 시각 전에는");
        assertThat(order.getStatus()).isEqualTo(OrderState.PENDING);
    }

    @Test
    void 만료시각과_같은_순간부터_만료할_수_있다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 30);
        Order order = createOrder(expiresAt);

        order.expire(expiresAt);

        assertThat(order.getStatus()).isEqualTo(OrderState.EXPIRED);
        assertThat(order.getExpiredAt()).isEqualTo(expiresAt);
    }

    /** 주문을 쓰는 곳은 상태가 아니라 이 값을 본다. 만료 시각이 지난 PENDING은 DB 상태와 무관하게 EXPIRED다. */
    @Test
    void 만료_시각이_지난_pending은_EXPIRED로_보고_종료된_주문은_그대로_본다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 30);
        Order pending = createOrder(expiresAt);
        Order canceled = createOrder(expiresAt);
        canceled.cancel(expiresAt.minusMinutes(1));

        assertThat(pending.effectiveStatus(expiresAt.minusNanos(1))).isEqualTo(OrderState.PENDING);
        assertThat(pending.effectiveStatus(expiresAt)).isEqualTo(OrderState.EXPIRED);
        assertThat(pending.getStatus()).isEqualTo(OrderState.PENDING);
        assertThat(canceled.effectiveStatus(expiresAt.plusMinutes(1))).isEqualTo(OrderState.CANCELED);
    }

    /** 총액은 좌석 단가의 합으로만 정의된다 — 바깥에서 계산한 값을 받지 않으므로 어긋날 경로가 없다. */
    @Test
    void 주문_좌석_컬렉션은_밖에서_직접_바꿀_수_없다() {
        Order order = createOrder(LocalDateTime.of(2026, 3, 15, 12, 30));

        assertThatThrownBy(() -> order.getOrderSeats().add(null)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void 총액은_추가한_좌석_단가의_합이다() {
        Order order = createOrder(LocalDateTime.of(2026, 3, 15, 12, 30));

        assertThat(order.getTotalAmount()).isEqualByComparingTo("0");

        order.addOrderSeat(501L, 42L, new BigDecimal("12000"), "R", "R석", "1F 가구역 A열 1번");
        order.addOrderSeat(502L, 43L, new BigDecimal("15000"), "S", "S석", "1F 가구역 A열 2번");

        assertThat(order.getTotalAmount()).isEqualByComparingTo("27000");
    }

    @Test
    void 종료된_주문에는_좌석을_추가할_수_없다() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 3, 15, 12, 30);
        Order order = createOrder(expiresAt);
        order.cancel(expiresAt.minusMinutes(1));

        assertThatThrownBy(() -> order.addOrderSeat(501L, 42L, new BigDecimal("12000"), "R", "R석", "1F 가구역 A열 1번"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("currentStatus=CANCELED");
        assertThat(order.getTotalAmount()).isEqualByComparingTo("0");
    }

    @Test
    void 남은_시간은_유효한_pending일_때만_1초_미만을_버린_초다() {
        LocalDateTime now = LocalDateTime.of(2026, 8, 12, 12, 0);

        assertThat(createOrder(now.plusMinutes(10)).remainingSeconds(now)).isEqualTo(600L);
        assertThat(createOrder(now.plusNanos(999_999_999L)).remainingSeconds(now))
                .isZero();
    }

    @Test
    void 만료_시각이_지났거나_종료된_주문의_남은_시간은_0이다() {
        LocalDateTime now = LocalDateTime.of(2026, 8, 12, 12, 0);
        Order canceled = createOrder(now.plusMinutes(10));
        canceled.cancel(now);

        assertThat(createOrder(now).remainingSeconds(now)).isZero();
        assertThat(createOrder(now.minusSeconds(1)).remainingSeconds(now)).isZero();
        assertThat(canceled.remainingSeconds(now)).isZero();
    }

    private Order createOrder(final LocalDateTime expiresAt) {
        return new Order(
                1L, 10L, "order-key", "hold-key", expiresAt, "show-title", expiresAt.minusDays(1), "venue-name");
    }
}
