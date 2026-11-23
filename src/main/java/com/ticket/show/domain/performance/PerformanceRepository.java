package com.ticket.show.domain.performance;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 회차 aggregate의 복원을 담당하는 도메인 Repository다. 구현은 Spring Data JPA가 만든다.
 *
 * <p>Show는 Performance와 다른 aggregate라 {@code showId} scalar로만 연결된다 — 여기서 join하지 않는다.
 */
public interface PerformanceRepository extends JpaRepository<Performance, Long> {
    List<Performance> findAllByShowIdOrderByStartTimeAscPerformanceNoAsc(Long showId);

    /** 대표 회차는 이 show에서 가장 먼저 만들어진(ID가 가장 작은) 회차다. */
    @Query("SELECT MIN(p.id) FROM Performance p WHERE p.showId = :showId")
    Optional<Long> findRepresentativePerformanceIdByShowId(@Param("showId") long showId);
}
