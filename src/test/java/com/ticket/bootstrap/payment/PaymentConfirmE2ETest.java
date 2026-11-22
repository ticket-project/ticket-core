package com.ticket.bootstrap.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import com.ticket.bootstrap.support.BookingE2ETestSupport;
import com.ticket.testsupport.FakeTossPayments;

import tools.jackson.databind.JsonNode;

/**
 * 좌석 선택 → 주문 → 결제 승인을 실제 HTTP로 관통한다(ADR 0025). 토스 자리에는 {@link FakeTossPayments}가 실제 HTTP로 응답한다.
 *
 * <p>응답만 보지 않고 DB의 주문·좌석·결제 시도 상태를 다시 읽는다. 결제는 PG와 DB가 따로 커밋되므로, 어긋남은 응답이 아니라 저장된 상태에서 드러난다.
 */
@SuppressWarnings("NonAsciiCharacters")
class PaymentConfirmE2ETest extends BookingE2ETestSupport {
    private static final long SEAT_ID = SEAT_IDS.get(0);

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Clock clock;

    @BeforeEach
    void resetFakeToss() {
        FakeTossPayments.reset();
    }

    @Test
    void 결제를_승인하면_주문이_확정되고_좌석이_판매_확정된다() {
        final String token = loginAsNewMember("pay-happy@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);

        final ResponseEntity<JsonNode> confirm = confirm(token, orderKey, "tgen_happy", SEAT_PRICE);

        assertThat(confirm.getStatusCode())
                .as("결제 승인 응답: %s", confirm.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(orderStatus(token, orderKey)).isEqualTo("CONFIRMED");
        assertThat(seatStateInDb(SEAT_ID)).isEqualTo("RESERVED");
        assertThat(seatStatus(token, SEAT_ID)).isEqualTo(SEAT_OCCUPIED);
        assertThat(paymentColumn("status", "tgen_happy")).isEqualTo("SUCCEEDED");
        assertThat(paymentColumn("method", "tgen_happy")).isEqualTo("카드");
        // 토스에는 시크릿 키 Basic 인증, 시도 키 멱등키, 서버 금액이 간다.
        assertThat(FakeTossPayments.requestsTo("/confirm")).singleElement().satisfies(request -> {
            assertThat(request.authorization()).isEqualTo(basicAuth("test_sk_fake"));
            assertThat(request.idempotencyKey()).isEqualTo(paymentColumn("payment_key", "tgen_happy"));
            assertThat(request.body())
                    .contains("\"orderId\":\"" + orderKey + "\"")
                    .contains("\"amount\":" + SEAT_PRICE);
        });
    }

    @Test
    void 금액이_주문_금액과_다르면_토스를_부르지_않는다() {
        final String token = loginAsNewMember("pay-amount@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);

        final ResponseEntity<JsonNode> confirm = confirm(token, orderKey, "tgen_amount", 100);

        assertError(confirm, HttpStatus.BAD_REQUEST, "E9002");
        assertThat(FakeTossPayments.requests()).isEmpty();
        assertThat(orderStatus(token, orderKey)).isEqualTo("PENDING");
    }

    /** 카드 거절은 결제 시도 한 번의 실패일 뿐이다. 주문은 기한까지 다른 결제로 다시 시도할 수 있다(ADR 0005). */
    @Test
    void 토스가_거절하면_시도만_실패하고_주문은_다시_결제할_수_있다() {
        final String token = loginAsNewMember("pay-reject@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        FakeTossPayments.rejectNextConfirm(403, "REJECT_CARD_COMPANY", "카드사에서 거절했습니다.");

        final ResponseEntity<JsonNode> rejected = confirm(token, orderKey, "tgen_rejected", SEAT_PRICE);

        assertError(rejected, HttpStatus.BAD_REQUEST, "E9004");
        assertThat(rejected.getBody().get("error").get("data").get("pgCode").asString())
                .isEqualTo("REJECT_CARD_COMPANY");
        assertThat(paymentColumn("status", "tgen_rejected")).isEqualTo("FAILED");
        assertThat(orderStatus(token, orderKey)).isEqualTo("PENDING");

        final ResponseEntity<JsonNode> retried = confirm(token, orderKey, "tgen_retried", SEAT_PRICE);

        assertThat(retried.getStatusCode()).as("재시도 응답: %s", retried.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(orderStatus(token, orderKey)).isEqualTo("CONFIRMED");
        assertThat(paymentColumn("attempt_no", "tgen_retried")).isEqualTo("2");
    }

    /** 토스가 승인하는 사이 결제 기한이 지나면 좌석이 이미 남에게 갔을 수 있다. 확정하지 않고 돈을 돌려준다. */
    @Test
    void 승인을_기다리는_사이_결제_기한이_지나면_결제를_취소한다() {
        final String token = loginAsNewMember("pay-late@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        FakeTossPayments.beforeNextConfirmResponse(() -> expireOrder(orderKey));

        final ResponseEntity<JsonNode> confirm = confirm(token, orderKey, "tgen_late", SEAT_PRICE);

        assertError(confirm, HttpStatus.CONFLICT, "E9005");
        assertThat(FakeTossPayments.requestsTo("/tgen_late/cancel"))
                .singleElement()
                .satisfies(request ->
                        assertThat(request.idempotencyKey()).isEqualTo(paymentColumn("payment_key", "tgen_late")));
        assertThat(paymentColumn("status", "tgen_late")).isEqualTo("CANCELED");
        assertThat(orderStatus(token, orderKey)).isEqualTo("EXPIRED");
        assertThat(seatStateInDb(SEAT_ID)).isEqualTo("AVAILABLE");
    }

    /** 취소마저 실패하면 돈이 빠진 채일 수 있다. 실패나 취소로 덮지 않고 결과 모름으로 남긴다. */
    @Test
    void 늦은_승인의_취소가_실패하면_시도를_결과_모름으로_남긴다() {
        final String token = loginAsNewMember("pay-late-cancel@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        FakeTossPayments.beforeNextConfirmResponse(() -> expireOrder(orderKey));
        FakeTossPayments.failNextCancel(500, "FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 시스템 처리 작업이 실패했습니다.");

        final ResponseEntity<JsonNode> confirm = confirm(token, orderKey, "tgen_late_cancel", SEAT_PRICE);

        assertError(confirm, HttpStatus.BAD_GATEWAY, "E9006");
        assertThat(FakeTossPayments.requestsTo("/tgen_late_cancel/cancel")).hasSize(1);
        assertThat(paymentColumn("status", "tgen_late_cancel")).isEqualTo("PROCESSING");
        assertThat(orderStatus(token, orderKey)).isEqualTo("EXPIRED");
    }

    /** 응답을 못 받은 결제는 돈이 빠졌을 수 있다. 실패로 단정하지 않고, 같은 주문의 새 시도도 막아 이중 결제를 피한다. */
    @Test
    void 토스_응답이_시간을_넘기면_결과_모름으로_남기고_새_시도를_막는다() {
        final String token = loginAsNewMember("pay-timeout@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        FakeTossPayments.delayNextConfirm(Duration.ofSeconds(3));

        final ResponseEntity<JsonNode> timedOut = confirm(token, orderKey, "tgen_timeout", SEAT_PRICE);

        assertError(timedOut, HttpStatus.BAD_GATEWAY, "E9006");
        assertThat(paymentColumn("status", "tgen_timeout")).isEqualTo("PROCESSING");
        assertThat(orderStatus(token, orderKey)).isEqualTo("PENDING");

        final ResponseEntity<JsonNode> retried = confirm(token, orderKey, "tgen_after_timeout", SEAT_PRICE);

        assertError(retried, HttpStatus.CONFLICT, "E9003");
        assertThat(FakeTossPayments.requestsTo("/confirm")).hasSize(1);
    }

    /** "이미 처리된 결제"는 4xx지만 실패가 아니다. 앞선 승인이 성공했을 수 있다. */
    @Test
    void 토스가_이미_처리된_결제라고_하면_실패로_단정하지_않는다() {
        final String token = loginAsNewMember("pay-processed@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        FakeTossPayments.rejectNextConfirm(400, "ALREADY_PROCESSED_PAYMENT", "이미 처리된 결제 입니다.");

        final ResponseEntity<JsonNode> confirm = confirm(token, orderKey, "tgen_processed", SEAT_PRICE);

        assertError(confirm, HttpStatus.BAD_GATEWAY, "E9006");
        assertThat(paymentColumn("status", "tgen_processed")).isEqualTo("PROCESSING");
    }

    /** 결제 버튼을 두 번 눌러 같은 토스 결제 번호가 겹쳐 오면, 뒤 요청은 앞 시도가 끝나기 전이라도 토스를 부르지 않는다. */
    @Test
    void 같은_결제가_겹쳐_오면_뒤_요청은_토스를_부르지_않는다() {
        final String token = loginAsNewMember("pay-double@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        final AtomicReference<ResponseEntity<JsonNode>> second = new AtomicReference<>();
        FakeTossPayments.beforeNextConfirmResponse(
                () -> second.set(confirm(token, orderKey, "tgen_double", SEAT_PRICE)));

        final ResponseEntity<JsonNode> first = confirm(token, orderKey, "tgen_double", SEAT_PRICE);

        assertThat(first.getStatusCode()).as("앞 요청 응답: %s", first.getBody()).isEqualTo(HttpStatus.OK);
        assertError(second.get(), HttpStatus.CONFLICT, "E9003");
        assertThat(FakeTossPayments.requestsTo("/confirm")).hasSize(1);
        assertThat(orderStatus(token, orderKey)).isEqualTo("CONFIRMED");
    }

    @Test
    void 확정된_주문을_다시_확정하면_토스를_다시_부르지_않는다() {
        final String token = loginAsNewMember("pay-twice@e2e.test");
        final String orderKey = createPendingOrder(token, SEAT_ID);
        assertThat(confirm(token, orderKey, "tgen_twice", SEAT_PRICE).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        final ResponseEntity<JsonNode> again = confirm(token, orderKey, "tgen_twice", SEAT_PRICE);

        assertError(again, HttpStatus.CONFLICT, "E9001");
        assertThat(FakeTossPayments.requestsTo("/confirm")).hasSize(1);
    }

    @Test
    void 남의_주문은_결제할_수_없다() {
        final String owner = loginAsNewMember("pay-owner@e2e.test");
        final String orderKey = createPendingOrder(owner, SEAT_ID);
        final String other = loginAsNewMember("pay-other@e2e.test");

        assertError(confirm(other, orderKey, "tgen_other", SEAT_PRICE), HttpStatus.FORBIDDEN, "E9000");
        assertThat(FakeTossPayments.requests()).isEmpty();
    }

    private String createPendingOrder(final String token, final long seatId) {
        final ResponseEntity<JsonNode> select =
                post("/api/v1/performances/" + PERFORMANCE_ID + "/seats/" + seatId + "/select", token);
        assertThat(select.getStatusCode()).as("좌석 선택 응답: %s", select.getBody()).isEqualTo(HttpStatus.OK);
        final ResponseEntity<JsonNode> create = restTemplate.exchange(
                "/api/v1/orders", HttpMethod.POST, authedJson(token, createOrderBody(seatId)), JsonNode.class);
        assertThat(create.getStatusCode()).as("주문 생성 응답: %s", create.getBody()).isEqualTo(HttpStatus.CREATED);
        return requireData(create.getBody(), "주문 생성").get("orderKey").asString();
    }

    private ResponseEntity<JsonNode> confirm(
            final String token, final String orderKey, final String paymentKey, final long amount) {
        final String body = """
                {"orderKey":"%s","paymentKey":"%s","amount":%d}""".formatted(orderKey, paymentKey, amount);
        return restTemplate.exchange(
                "/api/v1/payments/confirm", HttpMethod.POST, authedJson(token, body), JsonNode.class);
    }

    private String orderStatus(final String token, final String orderKey) {
        return requireData(get("/api/v1/orders/" + orderKey + "/status", token).getBody(), "주문 상태")
                .get("status")
                .asString();
    }

    /** 결제 기한과 좌석 선점 기한(= 주문 만료 시각)을 1초 전으로 당긴다. */
    private void expireOrder(final String orderKey) {
        final LocalDateTime past = LocalDateTime.now(clock).minusSeconds(1);
        jdbcTemplate.update("update orders set expires_at = ? where order_key = ?", past, orderKey);
        jdbcTemplate.update(
                "update performance_seats set held_until = ? where id in "
                        + "(select os.performance_seat_id from order_seats os join orders o on o.id = os.order_id "
                        + "where o.order_key = ?)",
                past,
                orderKey);
    }

    private String seatStateInDb(final long seatId) {
        return jdbcTemplate.queryForObject(
                "select state from performance_seats where performance_id = ? and seat_id = ?",
                String.class,
                PERFORMANCE_ID,
                seatId);
    }

    private String paymentColumn(final String column, final String providerPaymentKey) {
        return jdbcTemplate.queryForObject(
                "select " + column + "::text from payments where provider_payment_key = ?",
                String.class,
                providerPaymentKey);
    }

    private static String basicAuth(final String secretKey) {
        return "Basic " + Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));
    }

    private static void assertError(
            final ResponseEntity<JsonNode> response, final HttpStatus status, final String code) {
        assertThat(response.getStatusCode()).as("응답: %s", response.getBody()).isEqualTo(status);
        assertThat(response.getBody().get("error").get("code").asString()).isEqualTo(code);
    }
}
