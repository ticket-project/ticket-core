package com.ticket.booking.selection.usecase;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.booking.admission.JwtAdmissionVerifier;
import com.ticket.booking.exception.AdmissionErrorCode;
import com.ticket.booking.exception.AdmissionTokenException;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.salespolicy.domain.BookingWindow;
import com.ticket.booking.salespolicy.domain.HoldPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicyRepository;
import com.ticket.booking.salespolicy.domain.QueueMode;
import com.ticket.booking.salespolicy.domain.QueuePolicy;
import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.seat.domain.PerformanceSeatStateRow;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;
import com.ticket.booking.selection.domain.SeatSelectionStore.SelectResult;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class SelectSeatUseCaseTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-04T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
    private static final SelectSeatUseCase.Input INPUT = new SelectSeatUseCase.Input(10L, 20L, 1L, "admission-token");
    private static final SeatStatusEvent SELECTED = new SeatStatusEvent(10L, 501L, 20L, SeatStatusAction.SELECTED, NOW);

    @Mock
    private PerformanceSalesPolicyRepository performanceSalesPolicyRepository;

    @Mock
    private SeatSelectionStore seatSelectionStore;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @Mock
    private JwtAdmissionVerifier admissionVerifier;

    private SelectSeatUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase =
                // 실제 BookingEntryGuard를 mock repository/verifier 위에 씌운다 -- 그래야 "대기열이 필요할 때만
                // 검증"이라는 분기가 mock에 가려지지 않고 그대로 검증된다.
                new SelectSeatUseCase(
                        seatSelectionStore,
                        performanceSeatRepository,
                        new BookingEntryGuard(
                                new PerformanceSaleFinder(performanceSalesPolicyRepository), admissionVerifier),
                        CLOCK);
    }

    @Test
    void 정책_판정_좌석_검증_선택_순서로_수행한다() {
        PerformanceSalesPolicy policy = openPolicy(false);
        when(performanceSalesPolicyRepository.findById(10L)).thenReturn(Optional.of(policy));
        when(performanceSeatRepository.findSeatState(10L, 20L)).thenReturn(Optional.of(availableSeat()));
        stubSelect(SelectResult.SELECTED);

        useCase.execute(INPUT);

        InOrder inOrder = inOrder(performanceSalesPolicyRepository, performanceSeatRepository, seatSelectionStore);
        inOrder.verify(performanceSalesPolicyRepository).findById(10L);
        inOrder.verify(performanceSeatRepository).findSeatState(10L, 20L);
        // 검증에서 얻은 performanceSeatId와 회차 선점 한도를 넘긴다. 선점 확인과 SELECTED 발행은 저장소 스크립트가 선택과
        // 같은 순간에 한다.
        inOrder.verify(seatSelectionStore).selectIfAbsent(10L, 20L, "1", Duration.ofMinutes(5), 4, SELECTED);
    }

    /** 선점 확인은 선택 스크립트 안에서 선택과 같은 순간에 한다. 그래서 좌석 락 없이도 선택과 선점이 한 좌석에 함께 생기지 않는다. */
    @ParameterizedTest
    @CsvSource({"ALREADY_SELECTED, E4001", "LIMIT_EXCEEDED, E6001", "HELD, E6000"})
    void 선택_스크립트가_거절하면_결과별_오류로_답한다(final SelectResult result, final BookingErrorCode expected) {
        openPerformance();
        when(performanceSeatRepository.findSeatState(10L, 20L)).thenReturn(Optional.of(availableSeat()));
        stubSelect(result);

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", expected);
    }

    @Test
    void 대기열이_필요없는_회차는_입장_검사를_하지_않는다() {
        when(performanceSalesPolicyRepository.findById(10L)).thenReturn(Optional.of(openPolicy(false)));
        when(performanceSeatRepository.findSeatState(10L, 20L)).thenReturn(Optional.of(availableSeat()));
        stubSelect(SelectResult.SELECTED);

        useCase.execute(INPUT);

        verify(admissionVerifier, never()).verify(10L, 1L, "admission-token");
    }

    @Test
    void 대기열이_필요한_회차는_좌석_조회_전에_입장을_검사한다() {
        when(performanceSalesPolicyRepository.findById(10L)).thenReturn(Optional.of(openPolicy(true)));
        doThrow(new AdmissionTokenException(AdmissionErrorCode.E8000, "admission token missing"))
                .when(admissionVerifier)
                .verify(10L, 1L, "admission-token");

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(AdmissionTokenException.class)
                .hasFieldOrPropertyWithValue("errorCode", AdmissionErrorCode.E8000);

        verifyNoInteractions(performanceSeatRepository, seatSelectionStore);
    }

    @Test
    void 예매가_마감된_회차는_좌석을_조회하지_않는다() {
        when(performanceSalesPolicyRepository.findById(10L))
                .thenReturn(Optional.of(policy(NOW.minusHours(2), NOW.minusHours(1), false)));

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E3001);

        verifyNoInteractions(performanceSeatRepository, seatSelectionStore, admissionVerifier);
    }

    @Test
    void 회차에_없는_좌석이면_선택하지_않는다() {
        openPerformance();
        when(performanceSeatRepository.findSeatState(10L, 20L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E4000);

        verifyNoInteractions(seatSelectionStore);
    }

    @Test
    void 이미_판매된_좌석이면_선택하지_않는다() {
        openPerformance();
        when(performanceSeatRepository.findSeatState(10L, 20L))
                .thenReturn(Optional.of(seat(PerformanceSeatState.RESERVED)));

        assertThatThrownBy(() -> useCase.execute(INPUT))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E3003);

        verifyNoInteractions(seatSelectionStore);
    }

    private void stubSelect(final SelectResult result) {
        when(seatSelectionStore.selectIfAbsent(10L, 20L, "1", Duration.ofMinutes(5), 4, SELECTED))
                .thenReturn(result);
    }

    private void openPerformance() {
        when(performanceSalesPolicyRepository.findById(10L)).thenReturn(Optional.of(openPolicy(false)));
    }

    private PerformanceSeatStateRow availableSeat() {
        return seat(PerformanceSeatState.AVAILABLE);
    }

    private PerformanceSeatStateRow seat(final PerformanceSeatState state) {
        return new PerformanceSeatStateRow(501L, 20L, state);
    }

    private PerformanceSalesPolicy openPolicy(final boolean queueRequired) {
        return policy(NOW.minusHours(1), NOW.plusHours(1), queueRequired);
    }

    private PerformanceSalesPolicy policy(
            final LocalDateTime orderOpenTime, final LocalDateTime orderCloseTime, final boolean queueRequired) {
        return new PerformanceSalesPolicy(
                10L,
                new BookingWindow(orderOpenTime, orderCloseTime),
                new HoldPolicy(4, Duration.ofSeconds(300)),
                queueRequired ? new QueuePolicy(QueueMode.FORCE_ON, null) : new QueuePolicy(null, null));
    }
}
