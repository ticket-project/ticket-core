package com.ticket.bootstrap.migration;

import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.persistAudited;
import static com.ticket.bootstrap.migration.ModulithFlywayTestSupport.withValidatedModuleSchema;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;

import com.ticket.testsupport.PostgreSqlTestDatabase;
import com.ticket.venue.domain.Region;
import com.ticket.venue.domain.Seat;
import com.ticket.venue.domain.Venue;

/**
 * {@code venue} module이 {@code __root} + 자신의 migration만으로(booking·member·show 등 다른 module의 migration 없이)
 * {@link Seat}/{@link Venue} 매핑과 실제로 맞는 schema를 만들고, Venue별 좌석 주소 unique 제약이 실제로 동작하는지 검증한다. 뼈대는
 * {@link ModulithFlywayTestSupport#withValidatedModuleSchema}다.
 */
class VenueModuleSlicingSchemaTest {
    @Test
    void root_and_venue_migrations_alone_produce_a_schema_the_seat_venue_mapping_can_use() {
        withValidatedModuleSchema(
                PostgreSqlTestDatabase.newSchemaUrl("venue_slice"),
                "venue",
                session -> {
                    final Venue venueA = venue("Venue A");
                    final Venue venueB = venue("Venue B");
                    persistAudited(session, venueA);
                    persistAudited(session, venueB);

                    final Seat seatInVenueA = new Seat(venueA.getId(), "가", "A", "1", 1, 10.0, 20.0);
                    persistAudited(session, seatInVenueA);

                    session.clear();
                    final Seat found = session.find(Seat.class, seatInVenueA.getId());
                    assertThat(found).isNotNull();
                    assertThat(found.getVenueId()).isEqualTo(venueA.getId());
                    // 다른 Venue의 동일 좌석 주소는 성공한다.
                    persistAudited(session, new Seat(venueB.getId(), "가", "A", "1", 1, 10.0, 20.0));
                    // 같은 Venue 안 동일 좌석 주소는 unique 제약 위반이다.
                    final Seat duplicateInVenueA = new Seat(venueA.getId(), "가", "A", "1", 1, 99.0, 99.0);
                    assertThatThrownBy(() -> persistAudited(session, duplicateInVenueA))
                            .isInstanceOf(ConstraintViolationException.class);
                },
                Venue.class,
                Seat.class);
    }

    private static Venue venue(final String name) {
        return new Venue(
                name,
                name + " 주소",
                Region.SEOUL,
                BigDecimal.valueOf(37.5),
                BigDecimal.valueOf(127.0),
                "02-0000-0000",
                "https://example.com/venue.png",
                500,
                356,
                4.8);
    }
}
