package com.ticket.booking.seat.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import java.time.Clock;
import java.time.LocalDateTime;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import com.ticket.booking.admission.BookingEntryGuard;

import lombok.RequiredArgsConstructor;

/**
 * 회차 좌석을 고를 수 있는지 좌석당 1비트로 돌려준다. {@link GetOccupiedSeatsUseCase}를 대신할 새 계약이며 옛 API는 전후 측정 뒤 지운다.
 *
 * <p>예매 진입 검사는 요청마다 하고, 비트·좌석 수·회차 요약은 {@link SeatAvailabilityBitsReader}가 회차별 1초 재사용한다. 트랜잭션을 갖지 않는다 — 재사용 값을 기다리는 동안
 * DB connection을 쥐지 않게 한다.
 */
@Service
@RequiredArgsConstructor
public class GetSeatOccupancyUseCase {
    private final SeatAvailabilityBitsReader seatAvailabilityBitsReader;
    private final BookingEntryGuard bookingEntryGuard;
    private final Clock clock;

    public record Input(
            Long performanceId, Long memberId, @Nullable String admissionToken) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
            memberId = requirePositiveId(memberId, "memberId");
        }
    }

    /** 응답은 {@link SeatAvailabilityBitsReader.Snapshot} 그대로다. 재사용 값이라 호출한 쪽이 고치지 않는다. */
    public SeatAvailabilityBitsReader.Snapshot execute(final Input input) {
        bookingEntryGuard.check(
                input.performanceId(), input.memberId(), input.admissionToken(), LocalDateTime.now(clock));

        return seatAvailabilityBitsReader.read(input.performanceId());
    }
}
