package com.ticket.booking.seat.domain;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * 회차 좌석 aggregate의 복원과 booking local 조회를 담당한다. 응답 변환과 Redis 점유 반영은 use case가 한다. 구현은 Spring Data JPA가 만든다.
 *
 * <p>트랜잭션은 호출자가 정한다. 여기 선언한 조회는 바깥 트랜잭션이 있으면 그 connection을 같이 쓰고, 없으면 자동 커밋으로 한 번 실행하고 connection을 바로 돌려준다.
 */
public interface PerformanceSeatRepository extends Repository<PerformanceSeat, Long> {
    List<PerformanceSeat> findAllByPerformanceIdAndSeatIdIn(Long performanceId, Collection<Long> seatIds);

    /**
     * 좌석 선택 판정에 쓰는 좌석 한 건의 id와 상태만 UK_PERFORMANCE_SEATS_PERFORMANCE_SEAT 유니크 인덱스로 읽는다. 판정에 두 값만 쓰므로 엔티티로 읽지 않는다. 회차 존재와
     * 예매 가능 시각은 회차 정책이 판정하므로 조인이 필요 없다.
     */
    @Query("""
            select new com.ticket.booking.seat.domain.PerformanceSeatStateRow(s.id, s.seatId, s.state)
            from PerformanceSeat s
            where s.performanceId = :performanceId
              and s.seatId = :seatId
            """)
    Optional<PerformanceSeatStateRow> findSeatState(
            @Param("performanceId") Long performanceId, @Param("seatId") Long seatId);

    /** 판매 편성된 좌석을 seatId 오름차순으로 읽는다. 엔티티를 많이 읽으므로 호출자가 읽기 전용 트랜잭션 안에서 부른다. */
    @Query("select s from PerformanceSeat s where s.performanceId = :performanceId order by s.seatId")
    List<PerformanceSeat> findAllByPerformanceId(@Param("performanceId") Long performanceId);

    /** 좌석 상태 응답에 쓰는 세 열만 seatId 오름차순으로 읽는다. 엔티티로 읽지 않는 이유는 {@link PerformanceSeatStateRow}에 있다. */
    @Query("""
            select new com.ticket.booking.seat.domain.PerformanceSeatStateRow(s.id, s.seatId, s.state)
            from PerformanceSeat s
            where s.performanceId = :performanceId
            order by s.seatId
            """)
    List<PerformanceSeatStateRow> findStatesByPerformanceId(@Param("performanceId") Long performanceId);

    /** 판매 확정(RESERVED)된 좌석 번호만 읽는다. 상태 조건을 바인딩 값이 아닌 상수로 써야 PostgreSQL이 부분 인덱스 idx_performance_seats_reserved를 고른다. */
    @Query("""
            select s.seatId from PerformanceSeat s
            where s.performanceId = :performanceId
              and s.state = com.ticket.booking.seat.domain.PerformanceSeatState.RESERVED
            """)
    List<Long> findReservedSeatIds(@Param("performanceId") Long performanceId);

    /**
     * 좌석 임대를 적는다(ADR 0023). 판매 중이고 임대가 없거나 기한이 지난 좌석에만 적으므로, 돌려준 행 수가 요청 좌석 수보다 적으면 다른 활성 주문이 잡은 좌석이 있다. 같은 좌석을 동시에 적으면
     * 뒤 트랜잭션이 행 잠금을 기다렸다가, 앞이 커밋하면 조건을 다시 평가해 그 좌석을 적지 못한다. 열이 entity에 없어 native로 쓴다.
     */
    @Modifying
    @Query(value = """
            update performance_seats
               set held_by_hold_key = :holdKey, held_until = :heldUntil
             where id in (:ids)
               and state = 'AVAILABLE'
               and (held_until is null or held_until <= :now)
            """, nativeQuery = true)
    int lease(
            @Param("ids") Collection<Long> performanceSeatIds,
            @Param("holdKey") String holdKey,
            @Param("heldUntil") LocalDateTime heldUntil,
            @Param("now") LocalDateTime now);

    /** 이 hold가 잡은 좌석 임대의 기한을 {@code now}로 당겨 바로 풀어 준다. 그사이 다른 hold로 넘어간 좌석은 건드리지 않는다. */
    @Modifying
    @Query(value = """
            update performance_seats
               set held_until = :now
             where id in (:ids)
               and held_by_hold_key = :holdKey
            """, nativeQuery = true)
    int endLease(
            @Param("ids") Collection<Long> performanceSeatIds,
            @Param("holdKey") String holdKey,
            @Param("now") LocalDateTime now);
}
