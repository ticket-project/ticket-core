package com.ticket.bootstrap.migration;

import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.persistAudited;
import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.withValidatedModuleSchema;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;

import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.ticket.domain.Ticket;
import com.ticket.testsupport.PostgreSqlTestDatabase;

/**
 * {@code booking} module이 {@code __root} + 자신의 migration만으로(show·member 등 다른 module의 migration 없이)
 * {@link PerformanceSeat}· {@link Ticket} 매핑과 맞는 schema를 만들고({@code ddl-auto=validate}), CRUD와
 * {@code ticket_key}/{@code order_seat_id} unique 제약이 동작하는지 검증한다. {@code @DataJpaTest @ModuleSlicing}을 쓰려면
 * {@code verifyAutomatically = false}가 필요하다 ({@code BookingModuleTests}가 같은 이유로 쓴다) — 전체 애플리케이션 구조 검증은
 * {@code com.ticket.ModularityTests}가 전담한다.
 */
class BookingModuleSlicingSchemaTest {
    @Test
    void root_and_booking_migrations_alone_produce_a_schema_the_booking_mapping_can_use() {
        withValidatedModuleSchema(
                PostgreSqlTestDatabase.newSchemaUrl("booking_slice"),
                "booking",
                session -> {
                    final PerformanceSeat seat =
                            new PerformanceSeat(1L, 1L, 1L, PerformanceSeatState.AVAILABLE, BigDecimal.TEN);
                    persistAudited(session, seat);
                    session.clear();

                    final PerformanceSeat found = session.find(PerformanceSeat.class, seat.getId());
                    assertThat(found).isNotNull();
                    assertThat(found.getPerformanceId()).isEqualTo(1L);
                    assertThat(found.getSeatId()).isEqualTo(1L);
                    assertThat(found.getState()).isEqualTo(PerformanceSeatState.AVAILABLE);
                },
                PerformanceSeat.class);
    }

    @Test
    void root_and_booking_migrations_alone_produce_a_schema_the_ticket_mapping_can_use() {
        withValidatedModuleSchema(
                PostgreSqlTestDatabase.newSchemaUrl("booking_ticket_slice"),
                "booking",
                session -> {
                    final LocalDateTime now = LocalDateTime.now();
                    // 하나의 OrderSeat(orderSeatId=1)에는 Ticket이 최대 하나만 존재한다(`1:0..1`, ADR 0005).
                    persistAudited(session, Ticket.issue("ticket-key-1", 1L, 10L, now));
                    session.clear();
                    final Ticket loaded = session.createQuery(
                                    "from Ticket where orderSeatId = :orderSeatId", Ticket.class)
                            .setParameter("orderSeatId", 1L)
                            .getSingleResult();
                    assertThat(loaded.getTicketKey()).isEqualTo("ticket-key-1");
                    assertThat(loaded.getOwnerMemberId()).isEqualTo(10L);
                    assertThat(loaded.getStatus().name()).isEqualTo("ISSUED");
                    // 같은 order_seat_id로 두 번째 Ticket을 만들면 unique 제약 위반이다.
                    final Ticket duplicateOrderSeat = Ticket.issue("ticket-key-2", 1L, 20L, now);
                    assertThatThrownBy(() -> persistAudited(session, duplicateOrderSeat))
                            .isInstanceOf(ConstraintViolationException.class);
                    // ticket_key 중복도 (다른 orderSeatId라도) unique 제약 위반이다.
                    final Ticket duplicateTicketKey = Ticket.issue("ticket-key-1", 2L, 30L, now);
                    assertThatThrownBy(() -> persistAudited(session, duplicateTicketKey))
                            .isInstanceOf(ConstraintViolationException.class);
                    // 다른 orderSeatId, 다른 ticketKey는 정상 발급된다.
                    persistAudited(session, Ticket.issue("ticket-key-3", 3L, 30L, now));
                    session.clear();

                    final Long ticketCount = session.createQuery("select count(t) from Ticket t", Long.class)
                            .getSingleResult();
                    assertThat(ticketCount).isEqualTo(2L);
                },
                Ticket.class);
    }
}
