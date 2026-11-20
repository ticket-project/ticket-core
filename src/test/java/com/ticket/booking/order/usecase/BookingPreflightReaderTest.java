package com.ticket.booking.order.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.booking.admission.JwtAdmissionVerifier;
import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.salespolicy.domain.BookingWindow;
import com.ticket.booking.salespolicy.domain.HoldPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicy;
import com.ticket.booking.salespolicy.domain.PerformanceSalesPolicyRepository;
import com.ticket.booking.salespolicy.domain.QueuePolicy;
import com.ticket.booking.salespolicy.usecase.PerformanceSaleFinder;
import com.ticket.booking.seat.domain.PerformanceSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.booking.seat.domain.PerformanceSeatState;
import com.ticket.member.api.MemberLookupApi;
import com.ticket.shared.exception.NotFoundException;

/**
 * 예매 전 확인을 고정한다. 정상 주문이 부르는 {@code check}는 회원·좌석을 읽지 않고 트랜잭션도 열지 않는다(2026-11-20 D6). 실패한 요청에서만 부르는
 * {@code requireBookable}은 예전 예매 전 확인과 같은 오류 코드를 같은 순서로 낸다. 판매 정책·입장권 분기는 {@link CreateOrderUseCaseTest}가 이 reader를 실제로
 * 조립해 본다.
 */
@SuppressWarnings("NonAsciiCharacters")
@ExtendWith(MockitoExtension.class)
class BookingPreflightReaderTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 15, 19, 0);
    private static final long PERFORMANCE_ID = 1L;
    private static final long MEMBER_ID = 20L;
    private static final RequestedSeatIds SEAT_IDS = new RequestedSeatIds(List.of(10L, 20L));

    @Mock
    private PerformanceSalesPolicyRepository performanceSalesPolicyRepository;

    @Mock
    private JwtAdmissionVerifier admissionVerifier;

    @Mock
    private MemberLookupApi memberLookupApi;

    @Mock
    private PerformanceSeatRepository performanceSeatRepository;

    private BookingPreflightReader reader;

    @BeforeEach
    void setUp() {
        reader = new BookingPreflightReader(
                new BookingEntryGuard(new PerformanceSaleFinder(performanceSalesPolicyRepository), admissionVerifier),
                memberLookupApi,
                performanceSeatRepository);
        lenient()
                .when(performanceSalesPolicyRepository.findById(PERFORMANCE_ID))
                .thenReturn(Optional.of(openPolicy()));
    }

    /** 정상 주문의 확인은 캐시에서 끝나므로 connection을 빌리는 트랜잭션을 열지 않는다. */
    @Test
    void check는_트랜잭션을_열지_않는다() throws NoSuchMethodException {
        assertThat(BookingPreflightReader.class
                        .getDeclaredMethod(
                                "check",
                                Long.class,
                                Long.class,
                                RequestedSeatIds.class,
                                String.class,
                                LocalDateTime.class)
                        .isAnnotationPresent(Transactional.class))
                .isFalse();
    }

    @Test
    void check는_판매_정책을_돌려주고_회원과_좌석을_읽지_않는다() {
        final PerformanceSalesPolicy policy = reader.check(MEMBER_ID, PERFORMANCE_ID, SEAT_IDS, "admission-token", NOW);

        assertThat(policy.holdDuration()).isEqualTo(Duration.ofSeconds(600));
        verifyNoInteractions(memberLookupApi, performanceSeatRepository);
    }

    /** 실패한 요청에서만 부르고, 두 조회를 connection 한 번으로 끝낸다. */
    @Test
    void requireBookable은_읽기_전용_트랜잭션에서_수행한다() throws NoSuchMethodException {
        final Transactional transactional = BookingPreflightReader.class
                .getDeclaredMethod("requireBookable", Long.class, Long.class, RequestedSeatIds.class)
                .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.readOnly()).isTrue();
    }

    @Test
    void requireBookable은_회원_좌석_순서로_보고_모두_통과하면_아무것도_던지지_않는다() {
        final List<PerformanceSeat> seats =
                List.of(seat(PerformanceSeatState.AVAILABLE), seat(PerformanceSeatState.AVAILABLE));
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(PERFORMANCE_ID, SEAT_IDS.toList()))
                .thenReturn(seats);

        assertThatCode(() -> reader.requireBookable(MEMBER_ID, PERFORMANCE_ID, SEAT_IDS))
                .doesNotThrowAnyException();

        final InOrder inOrder = inOrder(memberLookupApi, performanceSeatRepository);
        inOrder.verify(memberLookupApi).requireActive(MEMBER_ID);
        inOrder.verify(performanceSeatRepository).findAllByPerformanceIdAndSeatIdIn(PERFORMANCE_ID, SEAT_IDS.toList());
    }

    @Test
    void 탈퇴했거나_없는_회원이면_좌석보다_먼저_거절한다() {
        doThrow(new NotFoundException()).when(memberLookupApi).requireActive(MEMBER_ID);

        assertThatThrownBy(() -> reader.requireBookable(MEMBER_ID, PERFORMANCE_ID, SEAT_IDS))
                .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(performanceSeatRepository);
    }

    @Test
    void 좌석개수가_일치하지_않으면_seatMismatch예외를_던진다() {
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(PERFORMANCE_ID, SEAT_IDS.toList()))
                .thenReturn(List.of(mock(PerformanceSeat.class)));

        assertThatThrownBy(() -> reader.requireBookable(MEMBER_ID, PERFORMANCE_ID, SEAT_IDS))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E4000);
    }

    @Test
    void 사용불가_좌석이_포함되면_notExistAvailableSeat예외를_던진다() {
        final List<PerformanceSeat> seats =
                List.of(seat(PerformanceSeatState.AVAILABLE), seat(PerformanceSeatState.RESERVED));
        when(performanceSeatRepository.findAllByPerformanceIdAndSeatIdIn(PERFORMANCE_ID, SEAT_IDS.toList()))
                .thenReturn(seats);

        assertThatThrownBy(() -> reader.requireBookable(MEMBER_ID, PERFORMANCE_ID, SEAT_IDS))
                .isInstanceOf(BookingException.class)
                .hasFieldOrPropertyWithValue("errorCode", BookingErrorCode.E3003);
    }

    private PerformanceSeat seat(final PerformanceSeatState state) {
        final PerformanceSeat performanceSeat = mock(PerformanceSeat.class);
        when(performanceSeat.getState()).thenReturn(state);
        return performanceSeat;
    }

    private PerformanceSalesPolicy openPolicy() {
        return new PerformanceSalesPolicy(
                PERFORMANCE_ID,
                new BookingWindow(NOW.minusHours(1), NOW.plusHours(3)),
                new HoldPolicy(4, Duration.ofSeconds(600)),
                new QueuePolicy(null, null));
    }
}
