package com.ticket.bootstrap.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.ticket.booking.hold.domain.HoldStore;
import com.ticket.booking.selection.domain.SeatSelectionStore;
import com.ticket.bootstrap.support.BookingE2ETestSupport;

import tools.jackson.databind.JsonNode;

/**
 * 좌석 조회부터 주문 취소까지를 실제 HTTP로 한 번 관통한다.
 *
 * <p>각 단계에서 응답만 보지 않고 좌석 상태를 다시 조회한다. 좌석 상태는 DB 상태와 Redis 점유를 합쳐 계산하므로(GetSeatStatusUseCase), 여기서 어긋나면 층 사이 연결이 깨진 것이다.
 * 단위 테스트는 각 층을 따로 보기 때문에 이 어긋남을 통과시킨다.
 */
@SuppressWarnings("NonAsciiCharacters")
class BookingHappyPathE2ETest extends BookingE2ETestSupport {
    private static final Duration ASYNC_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private HoldStore holdStore;

    @Autowired
    private SeatSelectionStore seatSelectionStore;

    @Test
    void 기존_프론트가_공연_가격과_좌석_배치도를_조회할_수_있다() {
        final ResponseEntity<JsonNode> show = restTemplate.getForEntity("/api/v1/shows/" + SHOW_ID, JsonNode.class);
        assertThat(show.getStatusCode()).isEqualTo(HttpStatus.OK);
        final JsonNode showData = requireData(show.getBody(), "공연 상세");
        assertThat(showData.get("grades").isArray()).isTrue();
        assertThat(showData.get("grades").isEmpty()).isFalse();

        final ResponseEntity<JsonNode> seatMap =
                restTemplate.getForEntity("/api/v1/shows/" + SHOW_ID + "/seats", JsonNode.class);
        assertThat(seatMap.getStatusCode()).isEqualTo(HttpStatus.OK);
        final JsonNode firstSeat =
                requireData(seatMap.getBody(), "공연별 좌석 배치도").get("seats").get(0);
        assertThat(firstSeat.get("seatId").asLong()).isIn(SEAT_IDS);
        assertThat(firstSeat.get("price").asInt()).isEqualTo(SEAT_PRICE);
        assertThat(firstSeat.get("gradeName").asText()).isNotBlank();
    }

    @Test
    void 좌석을_고르고_주문했다가_취소하면_좌석이_돌아온다() {
        final String token = loginAsNewMember("happy-path@e2e.test");
        final long seatId = SEAT_IDS.get(0);
        // 1. 시작 상태: fixture의 좌석 넷이 모두 판매 가능하다.
        assertThat(seatStatus(token, seatId)).isEqualTo(SEAT_AVAILABLE);
        assertThat(seatStatus(token, SEAT_IDS.get(1))).isEqualTo(SEAT_AVAILABLE);
        // 2. 좌석 선택. Redis에만 남는 임시 상태이고 DB는 바뀌지 않는다.
        final ResponseEntity<JsonNode> select =
                post("/api/v1/performances/" + PERFORMANCE_ID + "/seats/" + seatId + "/select", token);
        assertThat(select.getStatusCode()).as("좌석 선택 응답: %s", select.getBody()).isEqualTo(HttpStatus.OK);
        // 선택은 좌석 상태 조회에 점유로 보여야 한다. DB가 아니라 Redis에서 온 값이다.
        assertThat(seatStatus(token, seatId))
                .as("선택한 좌석이 점유로 보이지 않는다. 좌석 선택 Redis 키와 조회 쪽 키가 어긋났을 수 있다")
                .isEqualTo(SEAT_OCCUPIED);
        assertThat(seatStatus(token, SEAT_IDS.get(1))).as("고르지 않은 좌석까지 점유로 보인다").isEqualTo(SEAT_AVAILABLE);
        // 3. 주문 생성. 여기서 Redis hold와 DB PENDING 주문이 한 흐름으로 만들어진다.
        final ResponseEntity<JsonNode> create = restTemplate.exchange(
                "/api/v1/orders", HttpMethod.POST, authedJson(token, createOrderBody(seatId)), JsonNode.class);
        assertThat(create.getStatusCode()).as("주문 생성 응답: %s", create.getBody()).isEqualTo(HttpStatus.CREATED);
        assertThat(create.getHeaders().getFirst("X-Order-Key"))
                .as("주문 식별자를 헤더로 돌려주지 않는다")
                .isNotBlank();

        final String orderKey =
                requireData(create.getBody(), "주문 생성").get("orderKey").asText();
        assertThat(orderKey).isNotBlank();
        // 4. 주문 상세가 실제로 조회된다. 커밋이 끝났다는 뜻이다.
        final ResponseEntity<JsonNode> detail = get("/api/v1/orders/" + orderKey, token);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        final JsonNode order = requireData(detail.getBody(), "주문 상세");
        assertThat(order.get("status").asText()).isEqualTo("PENDING");
        // 5. 주문이 잡은 좌석은 hold로 계속 점유 상태여야 한다. Redis 선점 표시는 응답 전에 요청 스레드가 끝낸다(ADR 0026):
        //    응답 직후 선점 인덱스에 좌석이 있고 주문자의 선택은 지워져 있다. 기다리지 않고 바로 본다.
        assertThat(holdStore.getHoldingSeatIds(PERFORMANCE_ID))
                .as("주문 응답 직후 선점 표시가 없다")
                .containsExactly(seatId);
        assertThat(seatSelectionStore.getHolder(PERFORMANCE_ID, seatId))
                .as("주문 응답 직후 주문자의 선택이 남아 있다")
                .isNull();
        assertThat(seatStatus(token, seatId)).isEqualTo(SEAT_OCCUPIED);
        assertThat(seatStatus(token, SEAT_IDS.get(1))).as("주문하지 않은 좌석까지 점유됐다").isEqualTo(SEAT_AVAILABLE);
        // 6. 취소.
        final ResponseEntity<JsonNode> cancel = delete("/api/v1/orders/" + orderKey, token);
        assertThat(cancel.getStatusCode()).as("주문 취소 응답: %s", cancel.getBody()).isEqualTo(HttpStatus.OK);

        final ResponseEntity<JsonNode> afterCancel = get("/api/v1/orders/" + orderKey, token);
        assertThat(requireData(afterCancel.getBody(), "취소 후 주문").get("status").asText())
                .isEqualTo("CANCELED");
        // 7. 취소하면 좌석이 다시 팔 수 있는 상태로 돌아와야 한다.
        //    hold 해제는 커밋 뒤 비동기 event listener 경로를 타므로 여기도 폴링한다.
        await("취소한 좌석이 판매 가능으로 복귀").atMost(ASYNC_TIMEOUT).until(() -> SEAT_AVAILABLE.equals(seatStatus(token, seatId)));
    }

    /** 본인이 선택하지 않은 좌석으로는 주문할 수 없다(docs/adr/0021-order-requires-own-selection.md). */
    @Test
    void 좌석을_고르지_않으면_주문할_수_없다() {
        final String token = loginAsNewMember("no-selection@e2e.test");
        final long seatId = SEAT_IDS.get(2);

        final ResponseEntity<JsonNode> create = restTemplate.exchange(
                "/api/v1/orders", HttpMethod.POST, authedJson(token, createOrderBody(seatId)), JsonNode.class);

        assertThat(create.getStatusCode())
                .as("선택 없이 주문이 받아들여졌다. 응답: %s", create.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(create.getBody().get("error").get("code").asText()).isEqualTo("E4006");
    }
}
