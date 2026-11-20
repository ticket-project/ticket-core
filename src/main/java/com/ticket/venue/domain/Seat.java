package com.ticket.venue.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.ticket.shared.jpa.AuditedEntity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "SEATS")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Seat extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Venue id. 다른 aggregate라 id로만 참조한다. */
    @Column(name = "venue_id", nullable = false)
    private Long venueId;

    @Column(nullable = false)
    private String section;

    @Column(name = "row_no", nullable = false)
    private String rowNo;

    @Column(name = "seat_no", nullable = false)
    private String seatNo;

    private int floor;
    private double x;
    private double y;

    public Seat(
            final Long venueId,
            final String section,
            final String rowNo,
            final String seatNo,
            final int floor,
            final double x,
            final double y) {
        this.venueId = venueId;
        this.section = section;
        this.rowNo = rowNo;
        this.seatNo = seatNo;
        this.floor = floor;
        this.x = x;
        this.y = y;
    }
}
