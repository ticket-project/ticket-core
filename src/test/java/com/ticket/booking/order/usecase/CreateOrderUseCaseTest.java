package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.booking.admission.JwtAdmissionVerifier;
import com.ticket.booking.exception.AdmissionErrorCode;
import com.ticket.booking.exception.AdmissionTokenException;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.order.usecase.PendingOrderCreator.CreatedOrder;
import com.ticket.booking.salespolicy.domain.BookingWindow;
import com.ticket.booking.salespolicy.domain.HoldPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicyRepository;
import com.ticket.booking.salespolicy.domain.QueueMode;
import com.ticket.booking.salespolicy.domain.QueuePolicy;
import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;
import com.ticket.booking.seat.port.SeatStatusEvent;
import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.selection.domain.SeatSelectionStore;
import com.ticket.shared.exception.InvalidRequestException;
import com.ticket.shared.exception.NotFoundException;

/**
 * 주문 생성 workflow를 고정한다(ADR 0024·0026): 입장 확인 → 본인 선택 확인 → DB 트랜잭션({@link PendingOrderCreator}) → 커밋 뒤 선점 표시. 실제
 * {@link BookingEntryGuard}를 mock 저장소 위에 씌워 "어떤 조건에서 어떤 오류가 나고, 그때 뒤 단계로 넘어가지 않는가"를 본다. Redis는 DB보다 먼저 바뀌지 않으므로 주문 저장이
 * 실패한 경우 선점 표시가 한 번도 불리지 않아야 한다.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings("NonAsciiCharacters")
class CreateOrderUseCaseTest {
    private static final Duration HOLD_DURATION = Duration.ofSeconds(600);
    private static final LocalDateTime FIXED_NOW = LocalDateTime.of(2026, 3, 15, 19, 0);
    private static final long PERFORMANCE_ID = 10L;
    private static final long MEMBER_ID = 20L;
    private static final String ADMISSION_TOKEN = "admission-token";
    /** {@code FIXED_NOW}(Asia/Seoul)에 선점 시간을 더한 DB 선점 기한을 절대 시각으로 바꾼 값이다. */
    private static final Instant HOLD_EXPIRES_AT = Instant.parse("2026-03-15T10:10:00Z");

    @Mock
    private PerformanceSalesPolicyRepository performanceSalesPolicyRepository;

    @Mock
    private JwtAdmissionVerifier admissionVerifier;

    @Mock
    private SeatSelectionStore seatSelectionStore;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private PendingOrderCreator pendingOrderCreator;

    @Mock
    private HoldStore holdStore;

    @Mock
    private TimeOrderedKeys timeOrderedKeys;

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-03-15T10:00:00Z"), ZoneId.of("Asia/Seoul"));
    private CreateOrderUseCase createOrderUseCase;

    @BeforeEach
    void setUp() {
        lenient().when(timeOrderedKeys.next("HOLD-")).thenReturn("hold-key");
        createOrderUseCase = new CreateOrderUseCase(
                new BookingEntryGuard(new PerformanceSaleFinder(performanceSalesPolicyRepository), admissionVerifier),
                seatSelectionStore,
                orderRepository,
                pendingOrderCreator,
                holdStore,
                timeOrderedKeys,
                fixedClock);
    }

    @Test
    void 중복된_좌석_ID가_있으면_예외를_던진다() {
        assertThatThrownBy(() -> createOrderUseCase.execute(input(List.of(3L, 1L, 3L))))
                .isInstanceOf(InvalidRequestException.class);

        verifyNoInteractions(
                performanceSalesPolicyRepository,
                admissionVerifier,
                seatSelectionStore,
                pendingOrderCreator,
                holdStore);
    }

    /**
     * DB가 먼저, Redis 표시는 커밋 뒤 요청 스레드에서 한 번이다(ADR 0026). 좌석마다 선점이 돌려준 performanceSeatId를 실은 HELD를 보내고, 표시는 DB 선점 기한과 같은
     * 절대 시각(앱 시계의 시간대로 바꾼 값)에 풀린다.
     */
    @Test
    void 본인_선택_좌석이면_주문을_저장한_뒤_선점을_표시한다() {
        final Hold hold = hold(List.of(3L, 7L));
        stubOpenPolicy(5);
        stubSelected(3L, 7L);
        when(pendingOrderCreator.create(hold)).thenReturn(created(seat(101L, 3L), seat(102L, 7L)));

        final CreateOrderUseCase.Output output = createOrderUseCase.execute(input(List.of(7L, 3L)));

        assertThat(output.orderKey()).isEqualTo("order-key");
        assertThat(output.status()).isEqualTo(OrderState.PENDING);
        assertThat(output.expiresAt()).isEqualTo(hold.expiresAt());
        assertThat(output.remainingSeconds()).isEqualTo(600L);
        final InOrder inOrder = inOrder(seatSelectionStore, pendingOrderCreator, holdStore);
        inOrder.verify(seatSelectionStore).getSelectedSeatIdsByMember(PERFORMANCE_ID, "20");
        inOrder.verify(pendingOrderCreator).create(hold);
        inOrder.verify(holdStore)
                .markHeld(
                        PERFORMANCE_ID,
                        "hold-key",
                        MEMBER_ID,
                        HOLD_EXPIRES_AT,
                        List.of(
                                new SeatStatusEvent(PERFORMANCE_ID, 101L, 3L, SeatStatusAction.HELD, FIXED_NOW),
                                new SeatStatusEvent(PERFORMANCE_ID, 102L, 7L, SeatStatusAction.HELD, FIXED_NOW)));
    }

    /** 표시 실패는 이미 커밋된 주문을 실패시키지 않는다. 판매 정확성은 DB 선점이 지킨다(ADR 0026). */
    @Test
    void 선점_표시가_실패해도_같은_주문_응답을_돌려준다() {
        final Hold hold = hold(List.of(3L));
        stubOpenPolicy(5);
        stubSelected(3L);
        when(pendingOrderCreator.create(hold)).thenReturn(created(seat(101L, 3L)));
        doThrow(new IllegalStateException("redis down"))
                .when(holdStore)
                .markHeld(eq(PERFORMANCE_ID), eq("hold-key"), eq(MEMBER_ID), eq(HOLD_EXPIRES_AT), any());

        final CreateOrderUseCase.Output output = createOrderUseCase.execute(input(List.of(3L)));

        assertThat(output)
                .isEqualTo(new CreateOrderUseCase.Output("order-key", OrderState.PENDING, hold.expiresAt(), 600L));
    }

    @Test
    void 예매가_마감된_회차는_선택도_DB도_보지_않는다() {
        when(performanceSalesPolicyRepository.findById(PERFORMANCE_ID))
                .thenReturn(Optional.of(policy(3, FIXED_NOW.minusHours(2), FIXED_NOW.minusHours(1), false)));

        assertError(List.of(1L, 2L), BookingErrorCode.E3001);

        verifyNoInteractions(admissionVerifier, seatSelectionStore, orderRepository, pendingOrderCreator, holdStore);
    }

    @Test
    void 최대_선점_가능_수량을_초과하면_선택도_DB도_보지_않는다() {
        stubOpenPolicy(2);

        assertError(List.of(1L, 2L, 3L), BookingErrorCode.E6001);

        verifyNoInteractions(seatSelectionStore, orderRepository, pendingOrderCreator, holdStore);
    }

    @Test
    void 대기열이_필요없는_회차는_입장_검사를_하지_않는다() {
        stubOpenPolicy(3);
        stubSelected(1L);
        when(pendingOrderCreator.create(any())).thenReturn(created(seat(101L, 1L)));

        createOrderUseCase.execute(input(List.of(1L)));

        verify(admissionVerifier, never()).verify(PERFORMANCE_ID, MEMBER_ID, ADMISSION_TOKEN);
    }

    @Test
    void 대기열이_필요한_회차는_입장_검사를_선택_확인보다_먼저_한다() {
        when(performanceSalesPolicyRepository.findById(PERFORMANCE_ID))
                .thenReturn(Optional.of(policy(3, FIXED_NOW.minusHours(1), FIXED_NOW.plusHours(3), true)));
        doThrow(new AdmissionTokenException(AdmissionErrorCode.E8000, "admission token missing"))
                .when(admissionVerifier)
                .verify(PERFORMANCE_ID, MEMBER_ID, ADMISSION_TOKEN);

        assertThatThrownBy(() -> createOrderUseCase.execute(input(List.of(1L, 2L))))
                .isInstanceOf(AdmissionTokenException.class)
                .hasFieldOrPropertyWithValue("errorCode", AdmissionErrorCode.E8000);

        verifyNoInteractions(seatSelectionStore, pendingOrderCreator, holdStore);
    }

    /** 선택 시간이 지나 풀린 것인지는 빠진 좌석이 있을 때만 만료 기록을 읽어 가른다(ADR 0021). */
    @Test
    void 빠진_좌석이_모두_최근에_만료됐으면_선택_시간_만료로_거절한다() {
        stubOpenPolicy(3);
        stubSelected(1L);
        when(seatSelectionStore.getRecentlyExpiredSeatIdsByMember(PERFORMANCE_ID, "20"))
                .thenReturn(Set.of(2L));

        assertError(List.of(1L, 2L), BookingErrorCode.E4007);

        verifyNoInteractions(pendingOrderCreator, holdStore);
    }

    @Test
    void 선택한_적_없는_좌석이_섞여_있으면_선택하지_않은_좌석으로_거절한다() {
        stubOpenPolicy(3);
        stubSelected();
        when(seatSelectionStore.getRecentlyExpiredSeatIdsByMember(PERFORMANCE_ID, "20"))
                .thenReturn(Set.of(1L));

        assertError(List.of(1L, 2L), BookingErrorCode.E4006);

        verifyNoInteractions(pendingOrderCreator, holdStore);
    }

    /** 같은 회원의 앞 주문이 커밋 뒤 선택을 정리했으면(더블클릭) 선택 오류가 아니라 진행 중 주문 오류다. */
    @Test
    void 선택이_없는데_같은_회원의_pending_주문이_있으면_진행중_주문_오류다() {
        stubOpenPolicy(3);
        stubSelected();
        when(orderRepository.existsByMemberIdAndPerformanceIdAndStatus(MEMBER_ID, PERFORMANCE_ID, OrderState.PENDING))
                .thenReturn(true);

        assertError(List.of(1L, 2L), BookingErrorCode.E5004);

        verify(seatSelectionStore, never()).getRecentlyExpiredSeatIdsByMember(PERFORMANCE_ID, "20");
        verifyNoInteractions(pendingOrderCreator, holdStore);
    }

    /** 같은 회원이 다른 좌석으로 동시에 주문하면 DB 유일 인덱스가 하나만 남긴다. Redis는 아직 바꾸지 않았으므로 되돌릴 것이 없다. */
    @Test
    void 주문_저장이_유일_제약에_걸리면_진행중_주문_오류이고_Redis를_건드리지_않는다() {
        stubCreateFails(new DataIntegrityViolationException("uk_orders_pending_member_performance"));

        assertError(List.of(3L, 7L), BookingErrorCode.E5004);

        verifyNoInteractions(holdStore);
    }

    /** 좌석 집합이 엇갈린 두 주문의 선점이 교착되면 PostgreSQL이 한쪽을 끊는다. 좌석 충돌로 답한다. */
    @Test
    void 좌석_선점이_교착되면_좌석_충돌이다() {
        stubCreateFails(new PessimisticLockingFailureException("deadlock detected"));

        assertError(List.of(3L, 7L), BookingErrorCode.E6000);

        verifyNoInteractions(holdStore);
    }

    /** 선점 부족(E6000·E5004)과 탈퇴 회원(E404)은 DB 트랜잭션이 정해 그대로 나간다. */
    @Test
    void 주문_저장의_업무_오류는_그대로_나가고_Redis를_건드리지_않는다() {
        stubCreateFails(new BookingException(BookingErrorCode.E6000));

        assertError(List.of(3L, 7L), BookingErrorCode.E6000);

        verifyNoInteractions(holdStore);
    }

    @Test
    void 탈퇴했거나_없는_회원이면_주문하지_않고_Redis를_건드리지_않는다() {
        stubCreateFails(new NotFoundException());

        assertThatThrownBy(() -> createOrderUseCase.execute(input(List.of(3L, 7L))))
                .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(holdStore);
    }

    /** DB 트랜잭션은 {@link PendingOrderCreator}만 연다. 이 use case가 열면 Redis 왕복이 그 안에 들어가 connection을 오래 쥔다. */
    @Test
    void use_case의_어느_method도_트랜잭션을_직접_열지_않는다() {
        assertThat(CreateOrderUseCase.class.isAnnotationPresent(Transactional.class))
                .isFalse();
        for (final Method method : CreateOrderUseCase.class.getDeclaredMethods()) {
            assertThat(method.isAnnotationPresent(Transactional.class))
                    .as("%s는 트랜잭션을 직접 열지 않는다", method.getName())
                    .isFalse();
        }
    }

    /** 입장·선택 확인은 통과하고 DB 트랜잭션이 {@code failure}로 실패한다. */
    private void stubCreateFails(final RuntimeException failure) {
        stubOpenPolicy(5);
        stubSelected(3L, 7L);
        when(pendingOrderCreator.create(hold(List.of(3L, 7L)))).thenThrow(failure);
    }

    private void stubOpenPolicy(final int maxSeatCount) {
        when(performanceSalesPolicyRepository.findById(PERFORMANCE_ID))
                .thenReturn(Optional.of(policy(maxSeatCount, FIXED_NOW.minusHours(1), FIXED_NOW.plusHours(3), false)));
    }

    private void stubSelected(final Long... seatIds) {
        when(seatSelectionStore.getSelectedSeatIdsByMember(PERFORMANCE_ID, "20"))
                .thenReturn(Set.of(seatIds));
    }

    private void assertError(final List<Long> seatIds, final BookingErrorCode expected) {
        assertThatThrownBy(() -> createOrderUseCase.execute(input(seatIds)))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", expected);
    }

    private CreateOrderUseCase.Input input(final List<Long> seatIds) {
        return new CreateOrderUseCase.Input(PERFORMANCE_ID, seatIds, MEMBER_ID, ADMISSION_TOKEN);
    }

    private Hold hold(final List<Long> seatIds) {
        return new Hold("hold-key", MEMBER_ID, PERFORMANCE_ID, seatIds, FIXED_NOW.plusMinutes(10));
    }

    private static CreatedOrder created(final CreatedOrder.Seat... seats) {
        return new CreatedOrder("order-key", List.of(seats));
    }

    private static CreatedOrder.Seat seat(final long performanceSeatId, final long seatId) {
        return new CreatedOrder.Seat(performanceSeatId, seatId);
    }

    private PerformanceSalesPolicy policy(
            final Integer maxSeatCount,
            final LocalDateTime orderOpenTime,
            final LocalDateTime orderCloseTime,
            final boolean queueRequired) {
        return new PerformanceSalesPolicy(
                PERFORMANCE_ID,
                new BookingWindow(orderOpenTime, orderCloseTime),
                new HoldPolicy(maxSeatCount, HOLD_DURATION),
                queueRequired ? new QueuePolicy(QueueMode.FORCE_ON, null) : new QueuePolicy(null, null));
    }
}
