package com.ticket.booking.selection.usecase;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class DeselectAllSeatsUseCaseTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-04T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    @Mock
    private SeatSelectionStore seatSelectionStore;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    private DeselectAllSeatsUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new DeselectAllSeatsUseCase(seatSelectionStore, performanceSeatRepository, CLOCK);
    }

    /** 선택 중인 좌석마다 미리 한 번에 조회한 performanceSeatId로 해제를 넘긴다. 해제와 발행은 좌석마다 저장소 스크립트 하나다. */
    @Test
    void 선택_중인_좌석마다_미리_조회한_performanceSeatId로_해제한다() {
        when(seatSelectionStore.getSelectedSeatIdsByMember(10L, "1")).thenReturn(Set.of(21L, 20L));
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(10L, List.of(20L, 21L)))
                .thenReturn(List.of(performanceSeat(20L, 501L), performanceSeat(21L, 502L)));

        useCase.execute(new DeselectAllSeatsUseCase.Input(10L, 1L));

        verify(seatSelectionStore).releaseIfOwned(10L, 20L, "1", deselected(20L, 501L));
        verify(seatSelectionStore).releaseIfOwned(10L, 21L, "1", deselected(21L, 502L));
    }

    @Test
    void 선택_중인_좌석이_없으면_좌석을_조회하지도_해제하지도_않는다() {
        when(seatSelectionStore.getSelectedSeatIdsByMember(10L, "1")).thenReturn(Set.of());

        useCase.execute(new DeselectAllSeatsUseCase.Input(10L, 1L));

        verify(performanceSeatRepository, times(0))
                .findAllByPerformanceIdAndSeatIdIn(
                        org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyList());
        verify(seatSelectionStore).getSelectedSeatIdsByMember(10L, "1");
        verifyNoMoreInteractions(seatSelectionStore);
    }

    private SeatStatusEvent deselected(final long seatId, final long performanceSeatId) {
        return new SeatStatusEvent(
                10L, performanceSeatId, seatId, SeatStatusAction.DESELECTED, LocalDateTime.now(CLOCK));
    }

    private PerformanceSeat performanceSeat(final long seatId, final long performanceSeatId) {
        PerformanceSeat seat = new PerformanceSeat(10L, seatId, 30L, PerformanceSeatState.AVAILABLE, BigDecimal.TEN);
        ReflectionTestUtils.setField(seat, "id", performanceSeatId);
        return seat;
    }
}
