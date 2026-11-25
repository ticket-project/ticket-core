package com.ticket.booking.hold.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.redisson.client.codec.StringCodec;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.persistence.SeatSelectionRedisKey;
import com.ticket.booking.websocket.SeatBatchBroadcaster;
import com.ticket.booking.websocket.SeatStatusRelay;
import com.ticket.testsupport.RedisRelayTestSupport;

/**
 * 선점 표시·해제가 <b>실제 Redis</b>에 남기는 상태와 relay 발행을 확인한다. 선점은 좌석을 판정하지 않으므로(ADR 0024) 표시는 그대로 쓰고, 다른 회원의 선택은 건드리지 않는다. 표시는
 * DB 선점 기한과 같은 절대 시각에 풀리고, 기한이 지난 표시는 쓰지 않는다(ADR 0025). 해제는 남이 잡은 좌석을 건드리거나 비었다고 알리지 않는다.
 */
@SuppressWarnings("NonAsciiCharacters")
class RedissonHoldStoreIntegrationTest extends RedisRelayTestSupport {
    private static final long PERFORMANCE_ID = 9_100L;
    private static final Long MEMBER_ID = 7L;
    private static final Long OTHER_MEMBER_ID = 8L;
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 15, 10, 0);

    private final RedissonHoldStore store = new RedissonHoldStore(
            redissonClient,
            new SeatStatusRelay(mock(SimpMessagingTemplate.class), mock(SeatBatchBroadcaster.class), JSON_MAPPER));

    @Test
    void 선점_표시는_좌석키와_인덱스를_쓰고_본인_선택을_지우고_좌석마다_HELD를_보낸다() {
        select(MEMBER_ID, 10L, 20L);

        markHeld("hold-ok", MEMBER_ID, 10L, 20L);

        assertThat(holder(10L)).isEqualTo("hold-ok");
        assertThat(holder(20L)).isEqualTo("hold-ok");
        assertThat(redissonClient
                        .getBucket(HoldRedisKey.hold(PERFORMANCE_ID, 10L), StringCodec.INSTANCE)
                        .remainTimeToLive())
                .isPositive()
                .isLessThanOrEqualTo(TTL.toMillis());
        assertThat(store.getHoldingSeatIds(PERFORMANCE_ID)).containsExactlyInAnyOrder(10L, 20L);
        assertThat(selector(10L)).isNull();
        assertThat(selector(20L)).isNull();
        assertThat(redissonClient
                        .getScoredSortedSet(SeatSelectionRedisKey.selectSeatIndex(PERFORMANCE_ID), StringCodec.INSTANCE)
                        .readAll())
                .isEmpty();
        // 같은 회원 선점을 가르던 메타 키는 더 쓰지 않는다(ADR 0024).
        assertThat(metaExists("hold-ok")).isFalse();
        awaitRelayed(SeatStatusAction.HELD, SeatStatusAction.HELD);
    }

    /** 선택 확인과 DB 선점 사이에 남이 다시 고른 좌석이다. DB 선점은 이 주문이 가졌으므로 표시는 하고, 그 회원의 선택은 그대로 둔다(그 회원은 주문 때 거절된다). */
    /** 비동기 처리나 재시도로 늦게 써도 DB 선점 기한을 넘겨 남지 않는다. 좌석 키와 점유 인덱스 모두 그 시각을 쓴다. */
    @Test
    void 선점_표시는_DB_선점_기한에_풀린다() {
        final Instant expiresAt = Instant.now().plus(Duration.ofMinutes(2)).truncatedTo(ChronoUnit.MILLIS);

        assertThat(store.markHeld(PERFORMANCE_ID, "hold-at", MEMBER_ID, expiresAt, events(SeatStatusAction.HELD, 10L)))
                .isTrue();

        assertThat(redissonClient
                        .getBucket(HoldRedisKey.hold(PERFORMANCE_ID, 10L), StringCodec.INSTANCE)
                        .remainTimeToLive())
                .isBetween(
                        Duration.ofMinutes(2).minusSeconds(10).toMillis(),
                        Duration.ofMinutes(2).toMillis());
        assertThat(redissonClient
                        .getScoredSortedSet(HoldRedisKey.holdSeatIndex(PERFORMANCE_ID), StringCodec.INSTANCE)
                        .getScore("10"))
                .isEqualTo((double) expiresAt.toEpochMilli());
    }

    /** 재처리가 선점 기한 뒤에 도착했다. 이미 끝난 주문이라 좌석을 점유로 되살리지 않고, 본인 선택도 알림도 건드리지 않는다. */
    @Test
    void 기한이_지난_선점은_표시하지_않는다() {
        select(MEMBER_ID, 10L);

        assertThat(store.markHeld(
                        PERFORMANCE_ID,
                        "hold-late",
                        MEMBER_ID,
                        Instant.now().minusSeconds(1),
                        events(SeatStatusAction.HELD, 10L)))
                .isFalse();

        assertThat(holder(10L)).isNull();
        assertThat(store.getHoldingSeatIds(PERFORMANCE_ID)).isEmpty();
        assertThat(selector(10L)).isEqualTo(MEMBER_ID.toString());
        assertNothingRelayedAfterMarker();
    }

    @Test
    void 다른_회원의_선택은_건드리지_않는다() {
        select(OTHER_MEMBER_ID, 10L);

        markHeld("hold-ok", MEMBER_ID, 10L);

        assertThat(holder(10L)).isEqualTo("hold-ok");
        assertThat(selector(10L)).isEqualTo(OTHER_MEMBER_ID.toString());
        awaitRelayed(SeatStatusAction.HELD);
    }

    @Test
    void 인덱스가_다른_자료형이면_아무것도_쓰지_않고_실패한다() {
        // 실제 Redis에 다른 자료형을 두어 인덱스 정리가 실패하게 한다. 첫 명령이라 좌석 키를 쓰기 전에 멈춘다.
        redissonClient
                .getBucket(HoldRedisKey.holdSeatIndex(PERFORMANCE_ID), StringCodec.INSTANCE)
                .set("wrong-type", TTL);
        select(MEMBER_ID, 10L);

        assertThatThrownBy(() -> markHeld("hold-single", MEMBER_ID, 10L)).isInstanceOf(RuntimeException.class);

        assertThat(holder(10L)).isNull();
        assertThat(selector(10L)).isEqualTo(MEMBER_ID.toString());
    }

    @Test
    void 해제는_이_hold만_지우고_비어_있는_좌석만_RELEASED를_보내고_반복해도_같다() {
        select(MEMBER_ID, 10L, 20L);
        setHolder(10L, "hold-mine");
        setHolder(20L, "other-hold");

        store.release(PERFORMANCE_ID, "hold-mine", events(SeatStatusAction.RELEASED, 10L, 20L));
        store.release(PERFORMANCE_ID, "hold-mine", events(SeatStatusAction.RELEASED, 10L, 20L));

        assertThat(holder(10L)).isNull();
        assertThat(holder(20L)).isEqualTo("other-hold");
        // 10번에는 아직 본인 선택 키가 남아 있어 비어 있지 않다. 20번은 남의 선점이다.
        assertNothingRelayedAfterMarker();
    }

    /** 2026-11-20 전 버전이 주문 앞에서 쓰던 메타 키가 남아 있을 수 있다. 해제가 함께 지운다. */
    @Test
    void 해제는_옛_버전의_메타_키도_지운다() {
        setHolder(10L, "old-hold");
        redissonClient
                .getBucket(HoldRedisKey.holdMeta("old-hold"), StringCodec.INSTANCE)
                .set(MEMBER_ID.toString(), TTL);

        store.release(PERFORMANCE_ID, "old-hold", events(SeatStatusAction.RELEASED, 10L));

        assertThat(holder(10L)).isNull();
        assertThat(metaExists("old-hold")).isFalse();
    }

    /** 주문 만료: hold 키는 만료 시각에 TTL로 먼저 사라지고, 청소가 몇 초 뒤 해제를 부른다. 그때도 비어 있으면 알려야 다른 사용자 화면에서 풀린다. */
    @Test
    void TTL로_이미_풀린_좌석도_비어_있으면_RELEASED를_보낸다() {
        store.release(PERFORMANCE_ID, "expired-hold", events(SeatStatusAction.RELEASED, 10L));

        awaitRelayed(SeatStatusAction.RELEASED);
    }

    @Test
    void 다시_선택된_좌석은_해제해도_비었다고_알리지_않는다() {
        select(OTHER_MEMBER_ID, 10L);

        store.release(PERFORMANCE_ID, "expired-hold", events(SeatStatusAction.RELEASED, 10L));

        assertNothingRelayedAfterMarker();
    }

    @Test
    void 점유_인덱스는_만료된_좌석을_돌려주지_않는다() {
        redissonClient
                .getScoredSortedSet(HoldRedisKey.holdSeatIndex(PERFORMANCE_ID), StringCodec.INSTANCE)
                .add(1, "10");
        select(MEMBER_ID, 20L);

        markHeld("hold-new", MEMBER_ID, 20L);

        assertThat(store.getHoldingSeatIds(PERFORMANCE_ID)).containsExactly(20L);
    }

    private void markHeld(final String holdKey, final Long memberId, final Long... seatIds) {
        store.markHeld(
                PERFORMANCE_ID, holdKey, memberId, Instant.now().plus(TTL), events(SeatStatusAction.HELD, seatIds));
    }

    private void select(final Long memberId, final Long... seatIds) {
        for (final Long seatId : seatIds) {
            redissonClient
                    .getBucket(SeatSelectionRedisKey.select(PERFORMANCE_ID, seatId), StringCodec.INSTANCE)
                    .set(memberId.toString(), TTL);
            redissonClient
                    .getScoredSortedSet(SeatSelectionRedisKey.selectSeatIndex(PERFORMANCE_ID), StringCodec.INSTANCE)
                    .add(Double.MAX_VALUE, seatId.toString());
        }
    }

    private void setHolder(final Long seatId, final String holdKey) {
        redissonClient
                .getBucket(HoldRedisKey.hold(PERFORMANCE_ID, seatId), StringCodec.INSTANCE)
                .set(holdKey, TTL);
    }

    private @Nullable String holder(final Long seatId) {
        return redissonClient
                .<String>getBucket(HoldRedisKey.hold(PERFORMANCE_ID, seatId), StringCodec.INSTANCE)
                .get();
    }

    private @Nullable String selector(final Long seatId) {
        return redissonClient
                .<String>getBucket(SeatSelectionRedisKey.select(PERFORMANCE_ID, seatId), StringCodec.INSTANCE)
                .get();
    }

    private boolean metaExists(final String holdKey) {
        return redissonClient
                        .getBucket(HoldRedisKey.holdMeta(holdKey), StringCodec.INSTANCE)
                        .get()
                != null;
    }

    private List<SeatStatusEvent> events(final SeatStatusAction action, final Long... seatIds) {
        return java.util.Arrays.stream(seatIds)
                .map(seatId -> new SeatStatusEvent(PERFORMANCE_ID, null, seatId, action, NOW))
                .toList();
    }
}
