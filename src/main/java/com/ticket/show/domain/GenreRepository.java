package com.ticket.show.domain;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 장르 메타 코드의 복원을 담당하는 도메인 Repository다. 구현은 Spring Data JPA가 만든다. */
public interface GenreRepository extends JpaRepository<Genre, Long> {
    List<Genre> findAllByOrderByCategoryIdAscNameAsc();

    @Query("""
            SELECT g
            FROM Genre g
            JOIN Category c ON c.id = g.categoryId
            WHERE c.code = :categoryCode
            ORDER BY g.name
            """)
    List<Genre> findAllByCategoryCodeOrderByName(@Param("categoryCode") String categoryCode);
}
