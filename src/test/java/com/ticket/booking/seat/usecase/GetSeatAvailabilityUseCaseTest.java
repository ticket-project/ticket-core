package com.ticket.booking.seat.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.booking.seat.domain.SeatOccupancy;
import com.ticket.booking.selection.domain.SeatSelectionStore;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class GetSeatAvailabilityUseCaseTest {
    @Mock
    private PerformanceSaleFinder performanceSaleFinder;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @Mock
    private PerformanceSaleInfoApi performanceSaleInfoApi;

    @Mock
    private HoldStore holdStore;

    @Mock
    private SeatSelectionStore seatSelectionStore;

    private GetSeatAvailabilityUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new GetSeatAvailabilityUseCase(
                performanceSaleFinder,
                performanceSeatRepository,
                performanceSaleInfoApi,
                new SeatOccupancy(seatSelectionStore, holdStore));
    }

    @Test
    void DB_좌석에서_선택_중인_좌석을_빼_잔여석을_계산한다() {
        // given
        List<PerformanceSeat> stateRows =
                List.of(PerformanceSeatFixture.seat(501L, 1L, 31L, PerformanceSeatState.AVAILABLE));
        PerformanceSaleSnapshot saleSnapshot = saleSnapshotWithGrade(31L, "VIP", "VIP석", 1);

        // seat 1은 selecting으로 점유돼 잔여석에서 빠진다. holding인 seat 2는 이 회차 좌석 목록에 없어 결과에 영향이 없다.
        stub(stateRows, saleSnapshot, Set.of(1L), Set.of(2L));
        // when
        GetSeatAvailabilityUseCase.Output output = useCase.execute(new GetSeatAvailabilityUseCase.Input(10L));
        // then
        assertThat(output.grades())
                .containsExactly(
                        new GetSeatAvailabilityUseCase.GradeResponse(31L, "VIP", "VIP석", BigDecimal.TEN, 1, 0L));
    }

    /** 옛 {@code SeatAvailabilityCalculatorTest}에서 옮겨 온다 — 집계가 use case의 private method가 됐다. */
    @Test
    void RESERVED_좌석은_잔여석에서_제외한다() {
        final List<PerformanceSeat> stateRows = List.of(
                PerformanceSeatFixture.seat(501L, 1L, 31L, PerformanceSeatState.AVAILABLE),
                PerformanceSeatFixture.seat(502L, 2L, 31L, PerformanceSeatState.RESERVED));

        stub(stateRows, saleSnapshotWithGrade(31L, "VIP", "VIP석", 1), Set.of(), Set.of());

        final GetSeatAvailabilityUseCase.Output output = useCase.execute(new GetSeatAvailabilityUseCase.Input(10L));

        assertThat(output.grades())
                .extracting(GetSeatAvailabilityUseCase.GradeResponse::availableSeats)
                .containsExactly(1L);
    }

    /** 좌석이 있으면 잔여석이 0이어도 등급은 결과에 남는다 — "매진"을 보여줘야 하기 때문이다. */
    @Test
    void 좌석이_있으면_잔여석이_0이어도_grade는_결과에_포함된다() {
        final List<PerformanceSeat> stateRows =
                List.of(PerformanceSeatFixture.seat(501L, 1L, 31L, PerformanceSeatState.RESERVED));

        stub(stateRows, saleSnapshotWithGrade(31L, "VIP", "VIP석", 1), Set.of(), Set.of());

        final GetSeatAvailabilityUseCase.Output output = useCase.execute(new GetSeatAvailabilityUseCase.Input(10L));

        assertThat(output.grades())
                .extracting(GetSeatAvailabilityUseCase.GradeResponse::availableSeats)
                .containsExactly(0L);
    }

    @Test
    void 이름이_같아도_performanceGradeId가_다르면_따로_집계한다() {
        // given
        List<PerformanceSeat> stateRows = List.of(
                PerformanceSeatFixture.seat(501L, 1L, 31L, PerformanceSeatState.AVAILABLE),
                PerformanceSeatFixture.seat(502L, 2L, 32L, PerformanceSeatState.AVAILABLE));
        PerformanceSaleSnapshot saleSnapshot = new PerformanceSaleSnapshot(
                10L,
                100L,
                "show-title",
                1L,
                "venue-name",
                null,
                Map.of(),
                Map.of(
                        31L,
                        new PerformanceSaleSnapshot.GradeInfo(31L, "VIP", "같은이름", 1, BigDecimal.TEN),
                        32L,
                        new PerformanceSaleSnapshot.GradeInfo(32L, "R", "같은이름", 2, BigDecimal.valueOf(5))));

        stub(stateRows, saleSnapshot, Set.of(), Set.of());
        // when
        GetSeatAvailabilityUseCase.Output output = useCase.execute(new GetSeatAvailabilityUseCase.Input(10L));
        // then
        assertThat(output.grades()).hasSize(2);
        assertThat(output.grades())
                .extracting(GetSeatAvailabilityUseCase.GradeResponse::performanceGradeId)
                .containsExactlyInAnyOrder(31L, 32L);
    }

    /** DB 읽기(판매 정책 캐시·좌석 편성)도 Redis·show 호출도 트랜잭션 없이 한다. use case가 트랜잭션을 열면 외부 호출이 connection을 쥔다. */
    @Test
    void use_case는_트랜잭션을_열지_않는다() throws NoSuchMethodException {
        assertThat(GetSeatAvailabilityUseCase.class.isAnnotationPresent(
                        org.springframework.transaction.annotation.Transactional.class))
                .isFalse();
        assertThat(GetSeatAvailabilityUseCase.class
                        .getDeclaredMethod("execute", GetSeatAvailabilityUseCase.Input.class)
                        .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class))
                .isFalse();
    }

    @Test
    void 회차의_좌석_상태가_없으면_show_판매_snapshot을_조회하지_않는다() {
        // given
        when(performanceSeatRepository.findAllByPerformanceId(10L)).thenReturn(List.of());
        // when
        useCase.execute(new GetSeatAvailabilityUseCase.Input(10L));
        // then
        verify(performanceSaleFinder).requirePolicy(10L);
        verify(performanceSaleInfoApi, org.mockito.Mockito.never())
                .getSaleSnapshot(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anySet());
    }

    private void stub(
            final List<PerformanceSeat> seats,
            final PerformanceSaleSnapshot saleSnapshot,
            final Set<Long> selectingSeatIds,
            final Set<Long> holdingSeatIds) {
        when(performanceSeatRepository.findAllByPerformanceId(10L)).thenReturn(seats);
        when(performanceSaleInfoApi.getSaleSnapshot(10L, Set.of())).thenReturn(saleSnapshot);
        when(seatSelectionStore.getSelectingSeatIds(10L)).thenReturn(selectingSeatIds);
        when(holdStore.getHoldingSeatIds(10L)).thenReturn(holdingSeatIds);
    }

    private PerformanceSaleSnapshot saleSnapshotWithGrade(
            final long performanceGradeId, final String gradeCode, final String gradeName, final int sortOrder) {
        return new PerformanceSaleSnapshot(
                10L,
                100L,
                "show-title",
                1L,
                "venue-name",
                null,
                Map.of(),
                Map.of(
                        performanceGradeId,
                        new PerformanceSaleSnapshot.GradeInfo(
                                performanceGradeId, gradeCode, gradeName, sortOrder, BigDecimal.TEN)));
    }
}
