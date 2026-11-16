package com.ticket.booking.seat.usecase;

import static com.ticket.shared.api.InputChecks.requirePositiveId;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import com.ticket.booking.admission.BookingEntryGuard;
import com.ticket.show.api.PerformanceSummarySnapshot;

import lombok.RequiredArgsConstructor;

/**
 * 회차에서 빈 좌석이 아닌 좌석 번호와 좌석 화면의 회차 요약을 돌려준다. 좌석 목록은 정적 seat-map에 있으므로 여기 없는 좌석은 AVAILABLE이다.
 *
 * <p>{@link GetSeatStatusUseCase}는 좌석 전체(15,000석이면 약 1MB)를 매번 만들어 보낸다. 이 use case는 점유된 좌석만 읽고 보내서 판매 초반 응답이 거의 비고, 매진
 * 직전에도 좌석 번호 목록 하나다.
 *
 * <p><b>점유 목록은 회차별로 1초 재사용한다({@link OccupiedSeatsReader}).</b> 바뀐 좌석은 WebSocket이 따로 알리고, 좌석 선택·선점 판정은 이 목록이 아니라 좌석 하나의
 * Redis 키를 상태를 바꾸는 스크립트 안에서 본다. 예매 진입 검사는 캐시 밖에서 요청마다 한다.
 *
 * <p><b>좌석 화면이 함께 그리는 회차 요약(제목·지역·시작 시각)도 같이 보낸다.</b> 요약을 따로 부르면 예매 사용자마다 HTTP 요청이 하나 더 든다(gatling-test capacity-log
 * 2026-10-19). 요약은 판매 중 바뀌지 않는 표시값이라 점유 목록과 같은 회차별 재사용에 넣는다. 요약 API({@code .../summary})는 그대로 둔다.
 */
@Service
@RequiredArgsConstructor
public class GetOccupiedSeatsUseCase {
    private final OccupiedSeatsReader occupiedSeatsReader;
    private final BookingEntryGuard bookingEntryGuard;
    private final Clock clock;

    public record Input(
            Long performanceId, Long memberId, @Nullable String admissionToken) {
        public Input {
            performanceId = requirePositiveId(performanceId, "performanceId");
            memberId = requirePositiveId(memberId, "memberId");
        }
    }

    /** DB에서 판매 확정된 좌석과 Redis에서 선택·선점 중인 좌석의 합집합, seatId 오름차순. 최대 1초 전 목록일 수 있다. */
    public record Output(List<Long> occupiedSeatIds, PerformanceSummarySnapshot summary) {}

    public Output execute(final Input input) {
        bookingEntryGuard.check(
                input.performanceId(), input.memberId(), input.admissionToken(), LocalDateTime.now(clock));

        final OccupiedSeatsReader.Snapshot snapshot = occupiedSeatsReader.read(input.performanceId());
        return new Output(snapshot.seatIds(), snapshot.summary());
    }
}
