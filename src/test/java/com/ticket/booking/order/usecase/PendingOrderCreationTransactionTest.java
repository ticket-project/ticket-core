package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.ticket.TicketApplication;
import com.ticket.booking.OrderCreated;
import com.ticket.booking.OrderTerminated;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.member.api.MemberAccountApi;
import com.ticket.member.api.SocialIdentity;
import com.ticket.member.api.SocialProvider;

import tools.jackson.databind.json.JsonMapper;

/**
 * 주문 생성 트랜잭션이 publication 없이 주문과 좌석 선점만 남기는지(ADR 0026), 롤백되면 선점까지 함께 사라지는지, 이미 저장된 {@code OrderCreated}·
 * {@code OrderTerminated} publication JSON이 계속 읽히는지 확인한다. {@code OrderCreated}는 주문 생성이 더는 발행하지 않지만, 앞 버전이 남긴
 * publication을 listener가 비울 때 읽는다.
 *
 * <p>좌석 선점은 Spring Data의 조회처럼 선언한 {@code UPDATE ... RETURNING}이다(2026-11-20 D6). 그 문장이 바깥 쓰기 트랜잭션에 함께 묶여 롤백되는지를 실제
 * PostgreSQL로 본다 — 묶이지 않으면 주문 없이 선점만 남아 그 좌석이 기한까지 팔리지 않는다.
 *
 * <p>Modulith의 JPA event publication registry는 {@code ApplicationEventPublisher.publishEvent}를 호출한 트랜잭션의
 * {@code EntityManager}를 그대로 타므로, 발행하면 커밋과 함께 event_publication row가 남는다. "남지 않는다"는 이 계약도 실제 event 저장 방식(entity scan,
 * serialization)에 의존하므로 전체 애플리케이션 컨텍스트({@link TicketApplication})로 확인한다 — 좁은 슬라이스 컨텍스트는 Modulith event entity를
 * entity-scan하지 않아 발행해도 row가 없다.
 */
@SuppressWarnings("NonAsciiCharacters")
class PendingOrderCreationTransactionTest extends BookingE2ETestSupport {
    private static final long SEAT_ID = SEAT_IDS.getFirst();

    @Autowired
    private PendingOrderCreator pendingOrderCreator;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private MemberAccountApi memberAccountApi;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JsonMapper jsonMapper;

    /** Modulith는 이 JsonMapper로 publication을 직렬화한다. 이미 저장된 publication JSON을 schemaVersion까지 그대로 읽어 재처리할 수 있어야 한다. */
    @Test
    void 저장된_publication_JSON을_읽는다() {
        // 2026-11-06 전에 저장된 schema 2. 선점 기한이 없어 listener가 표시하지 않고 넘긴다.
        final String createdV2 =
                "{\"eventId\":\"6f1c2f8a-3b1e-4a8f-9a77-0e9a1b2c3d4e\",\"schemaVersion\":2,\"orderId\":1,"
                        + "\"memberId\":2,\"holdKey\":\"hold\",\"performanceSeatIds\":[3],\"occurredAt\":\"2026-11-01T00:00:00Z\","
                        + "\"performanceId\":4,\"seatIds\":[5],\"performanceSeatIdBySeatId\":{\"5\":3}}";
        final OrderCreated readV2 = jsonMapper.readValue(createdV2, OrderCreated.class);
        assertThat(readV2.holdExpiresAt()).isNull();
        assertThat(readV2.performanceSeatIdBySeatId()).containsEntry(5L, 3L);

        final OrderCreated current = new OrderCreated(
                UUID.randomUUID(),
                OrderCreated.SCHEMA_VERSION,
                1L,
                2L,
                "hold",
                Set.of(3L),
                Instant.parse("2026-11-25T00:00:00Z"),
                4L,
                List.of(5L),
                Map.of(5L, 3L),
                Instant.parse("2026-11-25T00:10:00Z"));
        assertThat(jsonMapper.readValue(jsonMapper.writeValueAsString(current), OrderCreated.class))
                .isEqualTo(current);

        final String terminated =
                "{\"eventId\":\"0b0e7c1c-9a55-4b5e-9a49-6d1f0c3c2a11\",\"schemaVersion\":1,\"orderId\":1,"
                        + "\"memberId\":2,\"holdKey\":\"hold\",\"performanceSeatIds\":[3],\"reason\":\"EXPIRED\","
                        + "\"occurredAt\":\"2026-10-01T00:00:00Z\"}";

        final OrderTerminated readTerminated = jsonMapper.readValue(terminated, OrderTerminated.class);
        assertThat(readTerminated.reason()).isEqualTo("EXPIRED");
        assertThat(readTerminated.schemaVersion()).isEqualTo(OrderTerminated.SCHEMA_VERSION);
    }

    /**
     * Redis 선점 표시는 커밋 뒤 요청 스레드가 바로 쓴다(ADR 0026). 주문과 선점은 저장되고 publication은 남지 않는다 — 주문마다 publication INSERT와 처리 중·완료
     * UPDATE를 쓰지 않는다.
     */
    @Test
    void 성공하면_주문과_선점만_저장되고_publication은_남지_않는다() {
        final long memberId = memberId();
        final String holdKey = "atomicity-success-" + System.nanoTime();

        final String orderKey =
                pendingOrderCreator.create(hold(holdKey, memberId)).orderKey();

        assertThat(orderKey).isNotBlank();
        assertThat(orderRepository.findByOrderKeyAndMemberId(orderKey, memberId))
                .hasValueSatisfying(order -> assertThat(order.getHoldKey()).isEqualTo(holdKey));
        assertThat(holdKeyOnSeat()).isEqualTo(holdKey);
        assertThat(countPublicationsFor(holdKey)).isZero();
    }

    @Test
    void 롤백되면_주문과_선점이_함께_사라지고_publication도_없다() {
        final long memberId = memberId();
        final String holdKey = "atomicity-rollback-" + System.nanoTime();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    pendingOrderCreator.create(hold(holdKey, memberId));
                    throw new IllegalStateException("의도적인 롤백");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(countOrdersFor(holdKey)).isZero();
        assertThat(holdKeyOnSeat()).isNull();
        assertThat(countPublicationsFor(holdKey)).isZero();
    }

    long countOrdersFor(final String holdKey) {
        return entityManager
                .createQuery("select count(o) from Order o where o.holdKey = :holdKey", Long.class)
                .setParameter("holdKey", holdKey)
                .getSingleResult();
    }

    /**
     * 이 holdKey가 담긴 publication이 몇 건 있는지 센다. 주문 이벤트는 holdKey를 담는다. {@code completion-mode: update}라 listener가 이미 끝낸
     * publication도 {@code event_publication}에 남아 있으므로, 완료 여부와 상관없이 "트랜잭션이 publication을 남겼는가"를 센다.
     */
    long countPublicationsFor(final String holdKey) {
        final Number count = new TransactionTemplate(transactionManager).execute(status -> (Number) entityManager
                .createNativeQuery("select count(*) from event_publication where serialized_event like ?1")
                .setParameter(1, "%" + holdKey + "%")
                .getSingleResult());
        return count.longValue();
    }

    private @Nullable String holdKeyOnSeat() {
        return new TransactionTemplate(transactionManager).execute(status -> (String) entityManager
                .createNativeQuery("select held_by_hold_key from performance_seats where performance_id = ?1 "
                        + "and seat_id = ?2")
                .setParameter(1, PERFORMANCE_ID)
                .setParameter(2, SEAT_ID)
                .getSingleResult());
    }

    private static Hold hold(final String holdKey, final long memberId) {
        return new Hold(
                holdKey,
                memberId,
                PERFORMANCE_ID,
                List.of(SEAT_ID),
                LocalDateTime.now().plusMinutes(10));
    }

    private long memberId() {
        final String key = "atomicity-" + System.nanoTime();
        return memberAccountApi
                .resolveSocialAccount(
                        new SocialIdentity(SocialProvider.GOOGLE, key, key + "@test.local", true, "atomicity"))
                .memberId();
    }
}
