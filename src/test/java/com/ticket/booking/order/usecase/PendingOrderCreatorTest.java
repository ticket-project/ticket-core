package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.OrderCreated;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.order.domain.OrderSeat;
import com.ticket.booking.order.domain.OrderState;
import com.ticket.booking.seat.domain.HeldSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.member.api.MemberLookupApi;
import com.ticket.shared.exception.NotFoundException;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;

/**
 * 주문 생성의 DB 구간을 고정한다 — 한 트랜잭션 안의 순서(회원 확인 → 좌석 선점 → 표시값 → 저장)와 조립 결과(orderKey, PENDING, 표시 snapshot, 좌석 단가 합계). 실제
 * PostgreSQL에서의 선점·롤백은 {@link SeatHoldIntegrationTest}와 {@link PendingOrderCreationTransactionTest}가 본다.
 */
@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class PendingOrderCreatorTest {
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 3, 15, 12, 0);
    private static final long MEMBER_ID = 20L;
    private static final long PERFORMANCE_ID = 10L;
    private static final List<Long> SEAT_IDS = List.of(201L, 202L);

    @Mock
    private MemberLookupApi memberLookupApi;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    @Mock
    private PerformanceSaleInfoApi performanceSaleInfoApi;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private final Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    private PendingOrderCreator pendingOrderCreator;

    @BeforeEach
    void setUp() {
        pendingOrderCreator = new PendingOrderCreator(
                memberLookupApi,
                performanceSeatRepository,
                performanceSaleInfoApi,
                orderRepository,
                new TimeOrderedKeys(clock),
                eventPublisher,
                clock);
        lenient()
                .when(performanceSaleInfoApi.getSaleSnapshot(PERFORMANCE_ID, Set.copyOf(SEAT_IDS)))
                .thenReturn(saleSnapshot());
    }

    /** 회원 확인과 좌석 선점이 예전 읽기 트랜잭션을 대신한다(2026-11-20 D6). 탈퇴 회원은 좌석을 DB에 적기 전에 끊긴다. */
    @Test
    void 회원_확인_좌석_선점_표시값_저장_이벤트_발행_순서로_한다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN), heldSeat(102L, 202L, 2L, BigDecimal.valueOf(20)));
        saveAssigningId(55L);

        pendingOrderCreator.create(hold(SEAT_IDS));

        final InOrder inOrder = inOrder(
                memberLookupApi, performanceSeatRepository, performanceSaleInfoApi, orderRepository, eventPublisher);
        inOrder.verify(memberLookupApi).requireActive(MEMBER_ID);
        inOrder.verify(performanceSeatRepository)
                .holdAvailableSeats(
                        eq(PERFORMANCE_ID), eq(SEAT_IDS), eq("hold-key"), eq(EXPIRES_AT), any(LocalDateTime.class));
        inOrder.verify(performanceSaleInfoApi).getSaleSnapshot(PERFORMANCE_ID, Set.copyOf(SEAT_IDS));
        inOrder.verify(orderRepository).save(any(Order.class));
        inOrder.verify(eventPublisher).publishEvent(any(OrderCreated.class));
    }

    /**
     * Redis 선점 표시에 필요한 값을 이벤트에 모두 담는다(ADR 0025). listener는 주문을 다시 읽지 않으므로 좌석 번호순 좌석, 판매 좌석 id, DB 선점 기한이 빠지면 표시할 수 없다.
     */
    @Test
    void 주문_생성_이벤트에_회차_좌석_선점_기한을_담는다() {
        stubHold(heldSeat(102L, 202L, 2L, BigDecimal.valueOf(20)), heldSeat(101L, 201L, 1L, BigDecimal.TEN));
        saveAssigningId(55L);

        pendingOrderCreator.create(hold(SEAT_IDS));

        final ArgumentCaptor<OrderCreated> captor = ArgumentCaptor.forClass(OrderCreated.class);
        verify(eventPublisher).publishEvent(captor.capture());
        final OrderCreated event = captor.getValue();
        assertThat(event.schemaVersion()).isEqualTo(OrderCreated.SCHEMA_VERSION);
        assertThat(event.orderId()).isEqualTo(55L);
        assertThat(event.memberId()).isEqualTo(MEMBER_ID);
        assertThat(event.holdKey()).isEqualTo("hold-key");
        assertThat(event.performanceId()).isEqualTo(PERFORMANCE_ID);
        assertThat(event.seatIds()).containsExactly(201L, 202L);
        assertThat(event.performanceSeatIdBySeatId())
                .containsExactlyInAnyOrderEntriesOf(Map.of(201L, 101L, 202L, 102L));
        assertThat(event.performanceSeatIds()).containsExactlyInAnyOrder(101L, 102L);
        assertThat(event.holdExpiresAt())
                .isEqualTo(EXPIRES_AT.atZone(clock.getZone()).toInstant());
    }

    @Test
    void 저장하지_못하면_이벤트를_발행하지_않는다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN));

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(SEAT_IDS))).isInstanceOf(BookingException.class);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 탈퇴했거나_없는_회원이면_좌석을_선점하지_않는다() {
        doThrow(new NotFoundException()).when(memberLookupApi).requireActive(MEMBER_ID);

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(SEAT_IDS))).isInstanceOf(NotFoundException.class);

        verifyNoInteractions(performanceSeatRepository, orderRepository);
    }

    /** 이 회원의 PENDING 주문이 이미 좌석을 잡았으면(더블클릭) 좌석 충돌이 아니라 진행 중 주문 오류다. */
    @Test
    void 좌석_선점에_실패했는데_이_회원의_진행중_주문이_있으면_E5004로_거절한다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN));
        when(orderRepository.existsByMemberIdAndPerformanceIdAndStatus(MEMBER_ID, PERFORMANCE_ID, OrderState.PENDING))
                .thenReturn(true);

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(SEAT_IDS)))
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E5004));
        verify(orderRepository, never()).save(any(Order.class));
    }

    /** 다른 활성 주문이 잡은 좌석이 하나라도 있으면 저장하지 않는다(ADR 0023). */
    @Test
    void 좌석_선점에_하나라도_실패하면_E6000으로_거절하고_저장하지_않는다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN));

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(SEAT_IDS)))
                .isInstanceOfSatisfying(
                        BookingException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(BookingErrorCode.E6000));
        verify(orderRepository, never()).save(any(Order.class));
        verify(performanceSaleInfoApi, never()).getSaleSnapshot(anyLong(), any());
    }

    /** 금액은 show의 표시값이 아니라 선점이 돌려준 좌석 단가만으로 누적한다(ADR 0005). 돌려받은 순서와 상관없이 좌석 번호순으로 담는다. */
    @Test
    void 선점이_돌려준_좌석_단가_합계로_pending_주문과_orderSeat를_조립한다() {
        stubHold(heldSeat(102L, 202L, 2L, BigDecimal.valueOf(20)), heldSeat(101L, 201L, 1L, BigDecimal.TEN));
        saveAssigningId(55L);

        final String orderKey = pendingOrderCreator.create(hold(SEAT_IDS));

        final Order order = savedOrder();
        // 키 형식은 TimeOrderedKeysTest가 본다. 여기서는 주문 키 접두어와 저장된 키가 같은지만 본다.
        assertThat(orderKey).startsWith("ORDER-");
        assertThat(order.getOrderKey()).isEqualTo(orderKey);
        assertThat(order.getStatus()).isEqualTo(OrderState.PENDING);
        assertThat(order.getMemberId()).isEqualTo(MEMBER_ID);
        assertThat(order.getPerformanceId()).isEqualTo(PERFORMANCE_ID);
        assertThat(order.getHoldKey()).isEqualTo("hold-key");
        assertThat(order.getExpiresAt()).isEqualTo(EXPIRES_AT);
        // show가 준 표시값은 주문 생성 시점 그대로 박제된다(ADR 0005).
        assertThat(order.getShowTitleSnapshot()).isEqualTo("show-title");
        assertThat(order.getVenueNameSnapshot()).isEqualTo("venue-name");
        assertThat(order.getPerformanceStartAtSnapshot()).isEqualTo(LocalDateTime.of(2026, 3, 20, 19, 0));
        // 총액은 따로 더하지 않고 Order.addOrderSeat가 좌석 단가를 누적한 결과다.
        assertThat(order.getTotalAmount()).isEqualByComparingTo("30");
        // 좌석은 별도 Repository가 아니라 Order aggregate가 들고 있고, cascade로 함께 저장된다.
        assertThat(order.getOrderSeats()).extracting(OrderSeat::getSeatId).containsExactly(201L, 202L);
        assertThat(order.getOrderSeats())
                .extracting(OrderSeat::getPerformanceSeatId)
                .containsExactly(101L, 102L);
        assertThat(order.getOrderSeats())
                .extracting(OrderSeat::getUnitPrice)
                .containsExactly(BigDecimal.TEN, BigDecimal.valueOf(20));
        assertThat(order.getOrderSeats())
                .extracting(
                        OrderSeat::getGradeCodeSnapshot,
                        OrderSeat::getGradeNameSnapshot,
                        OrderSeat::getSeatLabelSnapshot)
                .containsExactly(
                        // 좌석 라벨은 SeatInfo.label()이 만든다 -- seatNo 그대로가 아니다.
                        tuple("VIP", "VIP석", "1F 가구역 A열 1번"), tuple("R", "R석", "1F 가구역 A열 2번"));
        assertThat(order.getOrderSeats())
                .allSatisfy(orderSeat -> assertThat(orderSeat.getOrder()).isSameAs(order));
    }

    @Test
    void 주문키는_주문마다_새로_생성한다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN));
        when(performanceSaleInfoApi.getSaleSnapshot(PERFORMANCE_ID, Set.of(201L)))
                .thenReturn(saleSnapshot());
        saveAssigningId(55L);

        final String first = pendingOrderCreator.create(hold(List.of(201L)));
        final String second = pendingOrderCreator.create(hold(List.of(201L)));

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void 좌석_표시값이_없으면_주문_생성에_실패한다() {
        stubHold(heldSeat(101L, 299L, 1L, BigDecimal.TEN));
        when(performanceSaleInfoApi.getSaleSnapshot(PERFORMANCE_ID, Set.of(299L)))
                .thenReturn(saleSnapshot());

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(List.of(299L))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("좌석 표시값");

        verifyNoInteractions(orderRepository);
    }

    @Test
    void 등급_표시값이_없으면_주문_생성에_실패한다() {
        stubHold(heldSeat(101L, 201L, 99L, BigDecimal.TEN));
        when(performanceSaleInfoApi.getSaleSnapshot(PERFORMANCE_ID, Set.of(201L)))
                .thenReturn(saleSnapshot());

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(List.of(201L))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("등급 표시값");

        verifyNoInteractions(orderRepository);
    }

    /** 저장 책임이 이 클래스로 모였으므로, 저장 실패의 전파도 여기서 고정한다. */
    @Test
    void 주문_저장_실패는_그대로_전파한다() {
        stubHold(heldSeat(101L, 201L, 1L, BigDecimal.TEN));
        when(performanceSaleInfoApi.getSaleSnapshot(PERFORMANCE_ID, Set.of(201L)))
                .thenReturn(saleSnapshot());
        when(orderRepository.save(any(Order.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThatThrownBy(() -> pendingOrderCreator.create(hold(List.of(201L))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 주문_생성_메서드는_트랜잭션으로_실행된다() throws NoSuchMethodException {
        assertThat(PendingOrderCreator.class
                        .getDeclaredMethod("create", Hold.class)
                        .isAnnotationPresent(Transactional.class))
                .isTrue();
    }

    private void stubHold(final HeldSeat... seats) {
        when(performanceSeatRepository.holdAvailableSeats(any(), any(), any(), any(), any()))
                .thenReturn(List.of(seats));
    }

    private void saveAssigningId(final long id) {
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            final Order order = invocation.getArgument(0);
            ReflectionTestUtils.setField(order, "id", id);
            return order;
        });
    }

    private Order savedOrder() {
        final ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(captor.capture());
        return captor.getValue();
    }

    private static Hold hold(final List<Long> seatIds) {
        return new Hold("hold-key", MEMBER_ID, PERFORMANCE_ID, seatIds, EXPIRES_AT);
    }

    private static HeldSeat heldSeat(
            final Long performanceSeatId,
            final Long seatId,
            final Long performanceGradeId,
            final BigDecimal unitPrice) {
        return new TestHeldSeat(performanceSeatId, seatId, performanceGradeId, unitPrice);
    }

    /** 선점 UPDATE의 RETURNING 행 대신 쓰는 값이다. */
    private record TestHeldSeat(Long getId, Long getSeatId, Long getPerformanceGradeId, BigDecimal getUnitPrice)
            implements HeldSeat {}

    private static PerformanceSaleSnapshot saleSnapshot() {
        return new PerformanceSaleSnapshot(
                PERFORMANCE_ID,
                1L,
                "show-title",
                1L,
                "venue-name",
                LocalDateTime.of(2026, 3, 20, 19, 0),
                Map.of(
                        201L,
                        new PerformanceSaleSnapshot.SeatInfo(201L, 1, "가", "A", "1"),
                        202L,
                        new PerformanceSaleSnapshot.SeatInfo(202L, 1, "가", "A", "2")),
                Map.of(
                        1L,
                        new PerformanceSaleSnapshot.GradeInfo(1L, "VIP", "VIP석", 1, BigDecimal.TEN),
                        2L,
                        new PerformanceSaleSnapshot.GradeInfo(2L, "R", "R석", 2, BigDecimal.valueOf(20))));
    }
}
