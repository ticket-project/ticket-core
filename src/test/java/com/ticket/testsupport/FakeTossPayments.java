package com.ticket.testsupport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
 * 토스페이먼츠 코어 API 대신 응답하는 가짜 PG 서버다. 실제 HTTP로 받으므로 클라이언트의 인증 헤더·본문·오류 변환까지 함께 검증된다.
 *
 * <p>기본 동작은 승인({@code DONE})과 취소 성공이다. 테스트가 다음 승인 응답을 거절로 바꾸거나({@link #rejectNextConfirm}), 승인 응답을 보내기 직전에 할 일을 끼워
 * 넣는다({@link #beforeNextConfirmResponse}) — 승인을 기다리는 사이 결제 기한이 지나는 상황을 만든다.
 *
 * <p>JVM 하나에 서버 하나를 띄운다. Spring 컨텍스트를 여러 테스트 클래스가 재사용하므로 base-url이 바뀌면 안 된다({@code CoreApplicationTestSupport}).
 */
public final class FakeTossPayments {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpServer SERVER = start();
    private static final List<Request> REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicReference<Rejection> NEXT_REJECTION = new AtomicReference<>();
    private static final AtomicReference<Runnable> BEFORE_NEXT_CONFIRM_RESPONSE = new AtomicReference<>();

    private FakeTossPayments() {}

    public static String baseUrl() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    /** 받은 요청과 끼워 둔 동작을 지운다. 테스트마다 처음에 부른다. */
    public static void reset() {
        REQUESTS.clear();
        NEXT_REJECTION.set(null);
        BEFORE_NEXT_CONFIRM_RESPONSE.set(null);
    }

    public static void rejectNextConfirm(final int status, final String code, final String message) {
        NEXT_REJECTION.set(new Rejection(status, code, message));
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

    private static void handle(final HttpExchange exchange) throws IOException {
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
                final String paymentKey = request.path().split("/")[3];
                respond(exchange, 200, payment(paymentKey, "CANCELED"));
            } else {
                respond(exchange, 404, "{\"code\":\"NOT_FOUND\",\"message\":\"없는 경로\"}");
            }
        }
    }

    private static void confirm(final HttpExchange exchange, final JsonNode body) throws IOException {
        final Runnable before = BEFORE_NEXT_CONFIRM_RESPONSE.getAndSet(null);
        if (before != null) {
            before.run();
        }
        final Rejection rejection = NEXT_REJECTION.getAndSet(null);
        if (rejection != null) {
            respond(
                    exchange,
                    rejection.status(),
                    "{\"code\":\"" + rejection.code() + "\",\"message\":\"" + rejection.message() + "\"}");
            return;
        }
        respond(exchange, 200, payment(body.get("paymentKey").asString(), "DONE"));
    }

    private static String payment(final String paymentKey, final String status) {
        return """
                {"paymentKey":"%s","status":"%s","method":"카드","approvedAt":"%s","totalAmount":0}""".formatted(
                paymentKey, status, OffsetDateTime.now(ZoneOffset.ofHours(9)).withNano(0));
    }

    private static void respond(final HttpExchange exchange, final int status, final String json) throws IOException {
        final byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 가짜 서버가 받은 요청이다. */
    public record Request(String method, String path, String authorization, String idempotencyKey, String body) {}

    private record Rejection(int status, String code, String message) {}
}
