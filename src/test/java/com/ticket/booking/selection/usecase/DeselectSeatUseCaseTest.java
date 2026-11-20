package com.ticket.booking.selection.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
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

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class DeselectSeatUseCaseTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-04T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final DeselectSeatUseCase.Input INPUT = new DeselectSeatUseCase.Input(10L, 20L, 1L);

    @Mock
    private SeatSelectionStore seatSelectionStore;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    private DeselectSeatUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new DeselectSeatUseCase(seatSelectionStore, performanceSeatRepository, CLOCK);
    }

    /** 해제 여부 판단과 발행은 저장소 스크립트가 한다. 이 use case는 알림 표시값(performanceSeatId)을 찾아 DESELECTED를 넘긴다. */
    @Test
    void 본인_선택이면_performanceSeatId를_찾아_DESELECTED와_함께_해제한다() {
        final PerformanceSeat performanceSeat =
                new PerformanceSeat(10L, 20L, 30L, PerformanceSeatState.AVAILABLE, BigDecimal.TEN);
        ReflectionTestUtils.setField(performanceSeat, "id", 501L);
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(10L, List.of(20L)))
                .thenReturn(List.of(performanceSeat));
        when(seatSelectionStore.releaseIfOwned(
                        10L,
                        20L,
                        "1",
                        new SeatStatusEvent(10L, 501L, 20L, SeatStatusAction.DESELECTED, LocalDateTime.now(CLOCK))))
                .thenReturn(true);

        useCase.execute(INPUT);

        verify(seatSelectionStore, never()).getHolder(10L, 20L);
    }

    @Test
    void 선택_정보가_없으면_예외_없이_끝난다() {
        when(seatSelectionStore.getHolder(10L, 20L)).thenReturn(null);

        assertThatCode(() -> useCase.execute(INPUT)).doesNotThrowAnyException();
    }

    @Test
    void 다른_회원이_선택한_좌석은_해제할_수_없다() {
        when(seatSelectionStore.getHolder(10L, 20L)).thenReturn("4");

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E4002);
    }
}
