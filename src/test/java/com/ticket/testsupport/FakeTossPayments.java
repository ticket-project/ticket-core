package com.ticket.testsupport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스페이먼츠 코어 API 대신 응답하는 가짜 PG 서버다. 실제 HTTP로 받으므로 클라이언트의 인증 헤더·본문·오류 변환·읽기 timeout까지 함께 검증된다.
 *
 * <p>JDK {@code HttpServer}로 직접 둔다. 요구는 실제 소켓을 거치는 응답 지연(timeout 재현)이다. {@code MockRestServiceServer}(spring-test)는 요청
 * 팩토리를 바꿔 끼워 소켓과 timeout을 거치지 않고, WireMock은 선언된 의존성이 아니다.
 *
 * <p>기본 동작은 승인({@code DONE})과 취소 성공이다. 테스트는 다음 한 번의 응답을 바꾼다: 승인 거절({@link #rejectNextConfirm}), 승인 지연
 * ({@link #delayNextConfirm}), 취소 실패({@link #failNextCancel}), 승인 응답 직전에 할 일({@link #beforeNextConfirmResponse}).
 *
 * <p>JVM 하나에 서버 하나를 띄운다. Spring 컨텍스트를 여러 테스트 클래스가 재사용하므로 base-url이 바뀌면 안 된다({@code CoreApplicationTestSupport}).
 */
public final class FakeTossPayments {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpServer SERVER = start();
    private static final List<Request> REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicReference<ErrorResponse> NEXT_CONFIRM_ERROR = new AtomicReference<>();
    private static final AtomicReference<ErrorResponse> NEXT_CANCEL_ERROR = new AtomicReference<>();
    private static final AtomicReference<Duration> NEXT_CONFIRM_DELAY = new AtomicReference<>();
    private static final AtomicReference<Runnable> BEFORE_NEXT_CONFIRM_RESPONSE = new AtomicReference<>();

    private FakeTossPayments() {}

    public static String baseUrl() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    /** 받은 요청과 끼워 둔 동작을 지운다. 테스트마다 처음에 부른다. */
    public static void reset() {
        REQUESTS.clear();
        NEXT_CONFIRM_ERROR.set(null);
        NEXT_CANCEL_ERROR.set(null);
        NEXT_CONFIRM_DELAY.set(null);
        BEFORE_NEXT_CONFIRM_RESPONSE.set(null);
    }

    public static void rejectNextConfirm(final int status, final String code, final String message) {
        NEXT_CONFIRM_ERROR.set(new ErrorResponse(status, code, message));
    }

    /** 다음 승인 응답을 늦춘다. 클라이언트 읽기 timeout보다 길면 클라이언트는 결과를 받지 못한다. */
    public static void delayNextConfirm(final Duration delay) {
        NEXT_CONFIRM_DELAY.set(delay);
    }

    public static void failNextCancel(final int status, final String code, final String message) {
        NEXT_CANCEL_ERROR.set(new ErrorResponse(status, code, message));
    }

    public static void beforeNextConfirmResponse(final Runnable action) {
        BEFORE_NEXT_CONFIRM_RESPONSE.set(action);
    }

    public static List<Request> requests() {
        return List.copyOf(REQUESTS);
    }

    public static List<Request> requestsTo(final String pathSuffix) {
        return REQUESTS.stream()
                .filter(request -> request.path().endsWith(pathSuffix))
                .toList();
    }

    private static HttpServer start() {
        try {
            final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/payments", FakeTossPayments::handle);
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (final IOException e) {
            throw new IllegalStateException("가짜 토스 서버를 띄우지 못했다", e);
        }
    }

    private static void handle(final HttpExchange exchange) {
        try (exchange) {
            final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            final Request request = new Request(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    body);
            REQUESTS.add(request);
            if (request.path().endsWith("/confirm")) {
                confirm(exchange, JSON.readTree(body));
            } else if (request.path().endsWith("/cancel")) {
                cancel(exchange, request.path().split("/")[3]);
            } else {
                respond(exchange, new ErrorResponse(404, "NOT_FOUND", "없는 경로"));
            }
        } catch (final IOException clientGone) {
            // 지연 응답을 보내기 전에 클라이언트가 timeout으로 연결을 끊었다. 재현하려던 상황이다.
        }
    }

    private static void confirm(final HttpExchange exchange, final JsonNode body) throws IOException {
        final Duration delay = NEXT_CONFIRM_DELAY.getAndSet(null);
        if (delay != null) {
            // 지연 응답은 다른 설정을 꺼내 쓰지 않는다. 잠든 사이 다음 테스트가 끼워 둔 설정을 가져가면 그 테스트가 흔들린다.
            sleep(delay);
            respond(exchange, 200, payment(body.get("paymentKey").asString(), "DONE"));
            return;
        }
        final Runnable before = BEFORE_NEXT_CONFIRM_RESPONSE.getAndSet(null);
        if (before != null) {
            before.run();
        }
        final ErrorResponse error = NEXT_CONFIRM_ERROR.getAndSet(null);
        if (error != null) {
            respond(exchange, error);
            return;
        }
        respond(exchange, 200, payment(body.get("paymentKey").asString(), "DONE"));
    }

    private static void cancel(final HttpExchange exchange, final String paymentKey) throws IOException {
        final ErrorResponse error = NEXT_CANCEL_ERROR.getAndSet(null);
        if (error != null) {
            respond(exchange, error);
            return;
        }
        respond(exchange, 200, payment(paymentKey, "CANCELED"));
    }

    private static String payment(final String paymentKey, final String status) {
        return """
                {"paymentKey":"%s","status":"%s","method":"카드","approvedAt":"%s","totalAmount":0}""".formatted(
                paymentKey, status, OffsetDateTime.now(ZoneOffset.ofHours(9)).withNano(0));
    }

    private static void respond(final HttpExchange exchange, final ErrorResponse error) throws IOException {
        respond(
                exchange,
                error.status(),
                "{\"code\":\"" + error.code() + "\",\"message\":\"" + error.message() + "\"}");
    }

    private static void respond(final HttpExchange exchange, final int status, final String json) throws IOException {
        final byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sleep(final Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 가짜 서버가 받은 요청이다. */
    public record Request(String method, String path, String authorization, String idempotencyKey, String body) {}

    /** 토스 오류 응답(상태 코드와 본문 {@code code}·{@code message})이다. */
    private record ErrorResponse(int status, String code, String message) {}
}
