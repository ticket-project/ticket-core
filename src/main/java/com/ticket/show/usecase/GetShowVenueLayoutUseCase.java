package com.ticket.show.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import org.jspecify.annotations.Nullable;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.ticket.shared.api.CacheNames;
import com.ticket.show.domain.show.Show;
import com.ticket.show.domain.show.ShowRepository;
import com.ticket.show.exception.ShowNotFoundException;
import com.ticket.venue.api.VenueLookupApi;
import com.ticket.venue.api.VenueSnapshot;

import lombok.RequiredArgsConstructor;

/**
 * show에 연결된 공연장의 좌석 맵 배치를 조회한다. venue 표시값은 venue module의 {@link VenueLookupApi}에서 조회한다 — show는 물리 공연장 entity를 참조하지 않는다.
 *
 * <p><b>공연별로 재사용한다</b>({@link CacheNames#SHOW_VENUE_LAYOUT}). 예매 화면에 들어오는 사용자마다 부르는데 캐시가 없으면 요청마다 DB 조회 두 번과 읽기 트랜잭션이
 * 돈다(docs/plans/core-cpu-per-user.md 4절). 유지 시간과 그 영향은 {@code shared.config.CacheConfig}에 있다.
 *
 * <p><b>이 클래스에는 {@code @Transactional}을 두지 않는다.</b> {@code sync = true}로 캐시를 기다리는 요청이 트랜잭션·DB connection을 쥐면 연결 풀과 캐시가
 * 서로 기다려 멈출 수 있다(gatling-test capacity-log P-022). 두 조회는 각자 짧은 읽기 트랜잭션을 연다 — {@code ShowRepository.findById}는 Spring
 * Data 기본 구현({@code SimpleJpaRepository}, 읽기 전용 트랜잭션), {@code VenueLookupService}는 클래스 {@code @Transactional(readOnly =
 * true)}다. {@code Show}는 연관관계가 없고(공연장은 id만 갖는다) 응답은 record라 트랜잭션 밖 lazy 로딩도 없다. OSIV도 꺼져 있다({@code application.yml}).
 */
@Service
@RequiredArgsConstructor
public class GetShowVenueLayoutUseCase {
    private final ShowRepository showRepository;
    private final VenueLookupApi venueLookupApi;

    public record Input(Long showId) {
        public Input {
            showId = requirePositiveId(showId, "showId");
        }
    }

    public record Output(@Nullable String name, int viewBoxWidth, int viewBoxHeight, double seatDiameter) {}

    @Cacheable(cacheNames = CacheNames.SHOW_VENUE_LAYOUT, key = "#input.showId()", sync = true)
    public Output execute(final Input input) {
        final Show show =
                showRepository.findById(input.showId()).orElseThrow(() -> new ShowNotFoundException(input.showId()));

        final VenueSnapshot venue = venueLookupApi.getVenueSnapshot(show.getVenueId());

        return new Output(
                venue.name(),
                venue.seatMapLayout().viewBoxWidth(),
                venue.seatMapLayout().viewBoxHeight(),
                venue.seatMapLayout().seatDiameter());
    }
}
