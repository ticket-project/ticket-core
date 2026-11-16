package com.ticket.booking.selection.usecase;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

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
import com.ticket.booking.selection.domain.SeatSelectionService;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class DeselectSeatUseCaseTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-04T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    @Mock
    private SeatSelectionService seatSelectionService;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    private DeselectSeatUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new DeselectSeatUseCase(seatSelectionService, performanceSeatRepository, CLOCK);
    }

    /** 해제 여부 판단과 발행은 저장소 스크립트가 한다. 이 use case는 알림 표시값(performanceSeatId)을 찾아 DESELECTED를 넘긴다. */
    @Test
    void 해제하며_performanceSeatId를_찾아_DESELECTED를_넘긴다() {
        final PerformanceSeat performanceSeat =
                new PerformanceSeat(10L, 20L, 30L, PerformanceSeatState.AVAILABLE, BigDecimal.TEN);
        ReflectionTestUtils.setField(performanceSeat, "id", 501L);
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(10L, List.of(20L)))
                .thenReturn(List.of(performanceSeat));

        useCase.execute(new DeselectSeatUseCase.Input(10L, 20L, 1L));

        verify(seatSelectionService)
                .deselect(
                        10L,
                        20L,
                        1L,
                        new SeatStatusEvent(10L, 501L, 20L, SeatStatusAction.DESELECTED, LocalDateTime.now(CLOCK)));
    }
}
