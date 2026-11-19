package com.ticket.booking.selection.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 좌석 한 자리의 선택을 해제한다.
 *
 * <p>해제 여부 판단과 좌석 상태 알림은 저장소의 해제 스크립트가 함께 처리한다 — 실제로 해제됐고 선점이 없을 때만 DESELECTED를 발행한다. 예전에는 실제 해제 여부와 무관하게 여기서 발행해, 이미
 * 만료된 선택을 해제 요청하면 남이 다시 잡은 좌석까지 비었다고 알렸다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeselectSeatUseCase {
    private final SeatSelectionStore seatSelectionStore;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final Clock clock;

    public record Input(Long performanceId, Long seatId, Long memberId) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
            seatId = requirePositiveId(seatId, "seatId");
            memberId = requirePositiveId(memberId, "memberId");
        }
    }

    /** 본인 선택이면 해제한다. 이미 만료됐거나 선택 정보가 없으면 조용히 끝나고, 남의 선택이면 E4002다. */
    public void execute(final Input input) {
        final SeatStatusEvent deselected = new SeatStatusEvent(
                input.performanceId(),
                findPerformanceSeatId(input.performanceId(), input.seatId()),
                input.seatId(),
                SeatStatusAction.DESELECTED,
                LocalDateTime.now(clock));
        if (seatSelectionStore.releaseIfOwned(
                input.performanceId(), input.seatId(), input.memberId().toString(), deselected)) {
            return;
        }
        final String holder = seatSelectionStore.getHolder(input.performanceId(), input.seatId());
        if (holder == null) {
            return;
        }
        log.warn(
                "좌석 선택 해제 권한이 없습니다. performanceId={}, seatId={}, requestMemberId={}, holderMemberId={}",
                input.performanceId(),
                input.seatId(),
                input.memberId(),
                holder);
        throw new BookingException(BookingErrorCode.E4002);
    }

    /** 알림 표시값이다. 회차 판매 좌석을 찾지 못하면 null이다 — 없어도 발행을 막지 않는다. */
    private @Nullable Long findPerformanceSeatId(final Long performanceId, final Long seatId) {
        return performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(performanceId, List.of(seatId)).stream()
                .findFirst()
                .map(PerformanceSeat::getId)
                .orElse(null);
    }
}
