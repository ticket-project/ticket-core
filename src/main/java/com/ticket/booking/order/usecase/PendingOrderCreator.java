package com.ticket.booking.order.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ticket.booking.exception.BookingErrorCode;
import com.ticket.booking.exception.BookingException;
import com.ticket.booking.hold.domain.Hold;
import com.ticket.booking.hold.domain.TimeOrderedKeys;
import com.ticket.booking.order.domain.Order;
import com.ticket.booking.order.domain.OrderRepository;
import com.ticket.booking.seat.domain.LeasedSeat;
import com.ticket.booking.seat.domain.PerformanceSeatRepository;
import com.ticket.member.api.MemberLookupApi;
import com.ticket.show.api.PerformanceSaleInfoApi;
import com.ticket.show.api.PerformanceSaleSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 주문 생성의 DB 구간이다. 회원 확인, 좌석 임대, 주문·주문 좌석 저장을 쓰기 트랜잭션 하나에서 한다. 주문과 주문 좌석과 임대가 함께 커밋되거나 함께 사라진다.
 *
 * <p><b>예매 전 읽기 트랜잭션을 따로 두지 않는다</b>(2026-11-20 D6). 예전에는 회원 확인과 좌석 판매 상태 확인을 Redis 선점 전에 읽기 트랜잭션 하나로 했다. 지금은 좌석 임대
 * UPDATE가 판매 가능 확인과 단가·등급 읽기를 함께 하고({@code RETURNING}), 회원 확인은 이 트랜잭션 맨 앞에서 한다. 주문 하나에 DB 문장 하나와 트랜잭션 하나가 줄었다. Redis
 * 선점은 이 트랜잭션 밖에서 이미 끝났으므로 Redis를 기다리는 동안 connection을 쥐지 않는다는 원칙(gatling-test capacity-log P-013)은 그대로다.
 *
 * <p>여기서 실패하면 호출자({@link CreateOrderUseCase})가 Redis 선점을 보상 해제하고, 실패한 요청에서만 원인을 다시 읽어 예전과 같은 오류 코드로 답한다.
 *
 * <p>주문 금액은 show가 준 표시값이 아니라 임대한 판매 좌석의 {@code unitPrice}로만 계산한다(ADR 0005). 총액은 따로 더하지 않고 {@code Order.addOrderSeat}가
 * 좌석 단가를 누적한다. 좌석은 Order aggregate의 자식이라 별도 Repository 없이 root를 저장할 때 함께 저장된다.
 *
 * <p><b>좌석의 최종 판정은 DB다</b>(ADR 0023). Redis hold를 잃어 다른 활성 주문이 잡은 좌석이 비어 보여도 임대에서 {@code E6000}으로 거절되고 트랜잭션이 롤백된다.
 */
@Service
@RequiredArgsConstructor
public class PendingOrderCreator {
    private final MemberLookupApi memberLookupApi;
    private final PerformanceSeatRepository performanceSeatRepository;
    private final PerformanceSaleInfoApi performanceSaleInfoApi;
    private final OrderRepository orderRepository;
    private final TimeOrderedKeys timeOrderedKeys;
    private final Clock clock;

    /** 만들어진 주문의 orderKey와 임대한 좌석. 트랜잭션 밖에서 entity를 다시 만지지 않도록 값만 돌려준다. */
    public record CreatedOrder(String orderKey, List<LeasedSeat> seats) {}

    @Transactional
    public CreatedOrder create(final Hold hold) {
        // 1. 예매할 수 있는 회원인가. 인증은 토큰의 서명·만료만 보므로 탈퇴 회원은 여기서 걸러진다 --
        //    좌석을 DB에 실제로 적기 직전, 이 트랜잭션 안에서 한 번만 확인한다.
        memberLookupApi.requireActive(hold.memberId());

        // 2. 좌석 임대. 판매 가능 확인과 주문에 남길 단가·등급 읽기를 함께 한다.
        final List<LeasedSeat> seats = leaseSeats(hold);

        // 3. 주문에 남길 표시값(공연·공연장 이름, 등급, 좌석 라벨). 회차 단위 값은 캐시다. 금액은 여기서 오지 않는다(ADR 0005).
        final PerformanceSaleSnapshot saleSnapshot =
                performanceSaleInfoApi.getSaleSnapshot(hold.performanceId(), Set.copyOf(hold.seatIds()));

        final Order order = new Order(
                hold.memberId(),
                hold.performanceId(),
                timeOrderedKeys.next("ORDER-"),
                hold.holdKey(),
                hold.expiresAt(),
                // ORDERS의 이 세 컬럼은 NOT NULL이다 -- 표시값이 없는 공연은 주문이 성립하지 않는다.
                // 여기서 막지 않으면 insert의 제약 위반이 CreateOrderUseCase에서 E5004로 번역된다.
                Objects.requireNonNull(saleSnapshot.showTitle(), "showTitle"),
                Objects.requireNonNull(saleSnapshot.performanceStartTime(), "performanceStartTime"),
                Objects.requireNonNull(saleSnapshot.venueName(), "venueName"));

        addSeatsToOrder(order, seats, saleSnapshot);

        // 선점 이력(hold_history)은 쓰지 않는다(2026-11-09). 읽는 곳이 없고 같은 내용이 orders·order_seats에 있다.
        return new CreatedOrder(orderRepository.save(order).getOrderKey(), seats);
    }

    /**
     * hold 만료 시각까지 좌석을 임대한다. 하나라도 못 적으면 이 회차 좌석이 아니거나 판매 불가이거나 다른 활성 주문의 좌석이다 — 어느 쪽인지는 호출자가 실패한 요청에서만 가른다. Redis hold는
     * 이 만료 시각보다 조금 늦게 풀리므로 정상 흐름에서는 실패하지 않는다. 돌려받는 행의 순서는 정해져 있지 않아 좌석 번호순으로 맞춘다.
     */
    private List<LeasedSeat> leaseSeats(final Hold hold) {
        final List<LeasedSeat> leased = performanceSeatRepository.leaseAvailableSeats(
                hold.performanceId(), hold.seatIds(), hold.holdKey(), hold.expiresAt(), LocalDateTime.now(clock));
        if (leased.size() != hold.seatIds().size()) {
            throw new BookingException(BookingErrorCode.E6000);
        }
        return leased.stream()
                .sorted(Comparator.comparing(LeasedSeat::getSeatId))
                .toList();
    }

    /** 주문 좌석마다 좌석 표시값과 등급 표시값을 붙여 Order에 더한다. 총액은 {@code addOrderSeat}가 좌석 단가로 누적한다. */
    private void addSeatsToOrder(
            final Order order, final List<LeasedSeat> seats, final PerformanceSaleSnapshot saleSnapshot) {
        for (final LeasedSeat seat : seats) {
            final PerformanceSaleSnapshot.SeatInfo seatInfo =
                    saleSnapshot.seatInfoBySeatId().get(seat.getSeatId());
            if (seatInfo == null) {
                throw new IllegalStateException("좌석 표시값을 찾을 수 없습니다. seatId=" + seat.getSeatId());
            }
            final PerformanceSaleSnapshot.GradeInfo gradeInfo =
                    saleSnapshot.gradeInfoByPerformanceGradeId().get(seat.getPerformanceGradeId());
            if (gradeInfo == null) {
                throw new IllegalStateException(
                        "등급 표시값을 찾을 수 없습니다. performanceGradeId=" + seat.getPerformanceGradeId());
            }
            order.addOrderSeat(
                    seat.getId(),
                    seat.getSeatId(),
                    seat.getUnitPrice(),
                    gradeInfo.gradeCode(),
                    gradeInfo.gradeName(),
                    seatInfo.label());
        }
    }
}
