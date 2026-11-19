package com.ticket.show.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import com.ticket.show.domain.Category;
import com.ticket.show.domain.Genre;
import com.ticket.show.domain.Grade;
import com.ticket.show.domain.Performer;
import com.ticket.show.domain.PerformerRepository;
import com.ticket.show.domain.performance.Performance;
import com.ticket.show.domain.performance.PerformanceGrade;
import com.ticket.show.domain.performance.PerformanceRepository;
import com.ticket.show.domain.show.SaleDisplayStatus;
import com.ticket.show.domain.show.Show;
import com.ticket.show.domain.show.ShowGenre;
import com.ticket.show.domain.show.ShowRepository;
import com.ticket.show.usecase.PerformanceShowRow;
import com.ticket.show.usecase.PerformanceSnapshotService.GradeRow;
import com.ticket.testsupport.persistence.ReadRepositoryTestSupport;
import com.ticket.venue.domain.Region;
import com.ticket.venue.domain.Venue;

/** 공연 상세 응답을 만들 때 쓰는 조회 조각들을 고정한다 — {@link ShowQuerydslRepository} 조회와 domain Repository 조회가 함께 한 응답을 이룬다. */
@Import(ShowQuerydslRepository.class)
@SuppressWarnings("NonAsciiCharacters")
class ShowQuerydslRepositoryDetailTest extends ReadRepositoryTestSupport {
    @Autowired
    private ShowQuerydslRepository showQuerydslRepository;

    @Autowired
    private ShowRepository showRepository;

    @Autowired
    private PerformerRepository performerRepository;

    @Autowired
    private PerformanceRepository performanceRepository;

    private Long showId;
    private Long venueId;
    private Long firstPerformanceId;

    @BeforeEach
    void setUp() throws Exception {
        Venue venue = persistVenue("예술의전당", Region.SEOUL);
        venueId = venue.getId();
        Performer performer = persistPerformer("홍길동");
        Category category = persistCategory("CONCERT", "콘서트");
        Genre genre = persistGenre("KPOP", "케이팝", category);
        Show show = persistShow(
                "단독 공연",
                venue,
                performer,
                321L,
                LocalDateTime.of(2026, 3, 10, 0, 0),
                LocalDateTime.of(2026, 3, 20, 23, 59));
        showId = show.getId();
        entityManager
                .createNativeQuery("update shows set image = :image where id = :id")
                .setParameter("image", "/api/images/shows/" + showId + ".png")
                .setParameter("id", showId)
                .executeUpdate();
        persistShowGenre(show, genre);
        Performance firstPerformance =
                persistPerformance(show, 1L, LocalDate.of(2026, 3, 16).atTime(14, 0));
        firstPerformanceId = firstPerformance.getId();
        Performance secondPerformance =
                persistPerformance(show, 2L, LocalDate.of(2026, 3, 16).atTime(19, 0));
        // ADR 0005: 가격은 회차(Performance) 단위로만 존재한다. 두 회차에 서로 다른 가격 범위를 둬
        // show 상세의 priceSummary가 회차 전체의 min/max를 파생하는지 확인한다.
        Grade vip = persistGrade("VIP", "VIP석");
        Grade r = persistGrade("R", "R석");
        persistPerformanceGrade(firstPerformance, vip, BigDecimal.valueOf(150000), 1);
        persistPerformanceGrade(firstPerformance, r, BigDecimal.valueOf(100000), 2);
        persistPerformanceGrade(secondPerformance, vip, BigDecimal.valueOf(180000), 1);
        flushAndClear();
    }

    @Test
    void 공연_상세에_쓰는_show_엔티티를_조회한다() {
        Optional<Show> result = showRepository.findById(showId);

        assertThat(result).isPresent();
        Show show = result.orElseThrow();
        assertThat(show.getTitle()).isEqualTo("단독 공연");
        assertThat(show.getVenueId()).isEqualTo(venueId);
        assertThat(show.getImage()).isEqualTo("/api/images/shows/" + showId + ".png");
        assertThat(show.saleDisplayStatusAt(LocalDateTime.of(2026, 3, 15, 12, 0)))
                .isEqualTo(SaleDisplayStatus.ON_SALE);
        assertThat(performerRepository
                        .findById(show.getPerformerId())
                        .orElseThrow()
                        .getName())
                .isEqualTo("홍길동");
    }

    @Test
    void 존재하지_않는_출연자_ID는_빈_결과를_반환한다() {
        assertThat(performerRepository.findById(Long.MAX_VALUE)).isEmpty();
    }

    @Test
    void 장르_일괄_조회는_빈_ID와_존재하지_않는_ID를_건너뛴다() {
        assertThat(showRepository.findGenreNamesByShowIds(java.util.List.of())).isEmpty();
        assertThat(showRepository.findGenreNamesByShowIds(java.util.List.of(Long.MAX_VALUE)))
                .isEmpty();
        assertThat(showRepository.findGenreNamesByShowIds(java.util.List.of(showId, showId, Long.MAX_VALUE)))
                .containsOnlyKeys(showId)
                .hasEntrySatisfying(showId, names -> assertThat(names).containsExactly("케이팝"));
    }

    @Test
    void 장르가_없는_공연은_장르_일괄_조회_결과에_포함하지_않는다() {
        entityManager
                .createQuery("DELETE FROM ShowGenre sg WHERE sg.showId = :id")
                .setParameter("id", showId)
                .executeUpdate();
        flushAndClear();

        assertThat(showRepository.findGenreNamesByShowIds(java.util.List.of(showId)))
                .isEmpty();
    }

    /** ADR 0005: show-level 가격표는 없다 — 회차 전체의 min/max를 파생한다. */
    @Test
    void 가격_요약은_회차_전체의_최소_최대다() {
        assertThat(showQuerydslRepository.findPriceSummary(showId).minPrice()).isEqualByComparingTo("100000");
        assertThat(showQuerydslRepository.findPriceSummary(showId).maxPrice()).isEqualByComparingTo("180000");
    }

    /** 대표 가격표는 ID가 가장 작은 회차의 등급을 표시 순서대로 준다. */
    @Test
    void 대표_회차의_등급을_표시_순서대로_조회한다() {
        assertThat(representativeGrades())
                .extracting(row ->
                        row.grade().getName() + ":" + row.performanceGrade().getPrice())
                // price는 DECIMAL(19, 2)라 소수 둘째 자리까지 읽힌다.
                .containsExactly("VIP석:150000.00", "R석:100000.00");
    }

    @Test
    void 대표_등급은_시작_시각이_아니라_회차_ID의_최솟값으로_고른다() {
        Long representativeId = performanceRepository
                .findRepresentativePerformanceIdByShowId(showId)
                .orElseThrow();
        entityManager
                .createQuery("UPDATE Performance p SET p.startTime = :startTime WHERE p.id = :id")
                .setParameter("startTime", LocalDateTime.of(2026, 4, 1, 14, 0))
                .setParameter("id", representativeId)
                .executeUpdate();
        flushAndClear();

        assertThat(representativeGrades())
                .extracting(row -> row.performanceGrade().getPerformance().getId())
                .containsExactly(representativeId, representativeId);
    }

    @Test
    void 대표_회차가_없으면_등급도_빈_목록이다() {
        assertThat(performanceRepository.findRepresentativePerformanceIdByShowId(Long.MAX_VALUE))
                .isEmpty();
    }

    @Test
    void 대표_회차에_등급이_없으면_다른_회차의_등급으로_대체하지_않는다() {
        Long representativeId = performanceRepository
                .findRepresentativePerformanceIdByShowId(showId)
                .orElseThrow();
        entityManager
                .createQuery("DELETE FROM PerformanceGrade pg WHERE pg.performance.id = :id")
                .setParameter("id", representativeId)
                .executeUpdate();
        flushAndClear();

        assertThat(representativeGrades()).isEmpty();
    }

    @Test
    void 회차를_시작_시각과_회차_번호_순서로_조회한다() {
        var performances = performanceRepository.findAllByShowIdOrderByStartTimeAscPerformanceNoAsc(showId);

        assertThat(performances).hasSize(2);
        assertThat(performances.getFirst().getPerformanceNo()).isEqualTo(1L);
        assertThat(performances.get(1).getPerformanceNo()).isEqualTo(2L);
    }

    @Test
    void 존재하지_않는_공연이면_empty를_반환한다() {
        assertThat(showRepository.findById(999999L)).isEmpty();
    }

    @Test
    void 회차와_공연의_표시값을_한_번에_읽는다() {
        PerformanceShowRow row =
                showQuerydslRepository.findPerformanceShow(firstPerformanceId).orElseThrow();

        assertThat(row.showId()).isEqualTo(showId);
        assertThat(row.title()).isEqualTo("단독 공연");
        assertThat(row.venueId()).isEqualTo(venueId);
        assertThat(row.startTime()).isEqualTo(LocalDate.of(2026, 3, 16).atTime(14, 0));
    }

    @Test
    void 없는_회차의_표시값은_빈_결과다() {
        assertThat(showQuerydslRepository.findPerformanceShow(Long.MAX_VALUE)).isEmpty();
    }

    @Test
    void 회차_등급과_그_등급을_한_번에_읽는다() {
        List<GradeRow> rows = showQuerydslRepository.findPerformanceGrades(firstPerformanceId);

        assertThat(rows)
                .extracting(
                        row -> row.grade().getCode(),
                        row -> row.performanceGrade().getPrice())
                .containsExactlyInAnyOrder(
                        tuple("VIP", BigDecimal.valueOf(150000).setScale(2)),
                        tuple("R", BigDecimal.valueOf(100000).setScale(2)));
    }

    /** GetShowDetailUseCase와 같은 2단 조회다 — 대표 회차 ID를 고른 뒤 그 회차의 등급을 표시 순서대로 읽는다. */
    private List<GradeRow> representativeGrades() {
        return performanceRepository
                .findRepresentativePerformanceIdByShowId(showId)
                .map(showQuerydslRepository::findPerformanceGrades)
                .orElse(List.of());
    }

    private Performer persistPerformer(final String name) throws Exception {
        Performer performer = new Performer(name, "https://example.com/performer.png");
        entityManager.persist(performer);
        return performer;
    }

    private Category persistCategory(final String code, final String name) throws Exception {
        Category category = new Category(code, name);
        entityManager.persist(category);
        return category;
    }

    private Genre persistGenre(final String code, final String name, final Category category) {
        Genre genre = new Genre(code, name, category.getId());
        entityManager.persist(genre);
        return genre;
    }

    private ShowGenre persistShowGenre(final Show show, final Genre genre) {
        ShowGenre showGenre = new ShowGenre(show.getId(), genre.getId());
        entityManager.persist(showGenre);
        return showGenre;
    }

    private Grade persistGrade(final String code, final String name) {
        Grade grade = new Grade(code, name);
        entityManager.persist(grade);
        return grade;
    }

    private PerformanceGrade persistPerformanceGrade(
            final Performance performance, final Grade grade, final BigDecimal price, final int sortOrder) {
        PerformanceGrade performanceGrade = new PerformanceGrade(performance, grade.getId(), price, sortOrder);
        entityManager.persist(performanceGrade);
        return performanceGrade;
    }
}
