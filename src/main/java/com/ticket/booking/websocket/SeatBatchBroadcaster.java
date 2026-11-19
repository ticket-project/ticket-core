package com.ticket.booking.websocket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompEncoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;
import org.springframework.web.socket.sockjs.transport.SockJsSession;

import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusBatch;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * 좌석 묶음 알림({@code /topic/performance/{performanceId}/seats/batch})을 Simple Broker를 거치지 않고, 최종 STOMP 프레임 바이트를 한 번 만들어 구독
 * 세션마다 그대로 쓴다(docs/plans/seat-batch-encode-once.md, 2026-11-19).
 *
 * <p><b>왜 브로커를 거치지 않나.</b> Simple Broker는 구독마다 새 메시지를 만들고, STOMP 처리기는 구독마다 프레임을 새로 인코딩해 텍스트 프레임으로 보낸다. 텍스트 프레임은 Tomcat이
 * 보낼 때마다 문자열을 UTF-8로 다시 바꾼다. 같은 알림을 구독자 수만큼 다시 만드는 일이 운영 Core CPU의 약 17%였다(2026-11-18 프로파일). 여기서는 구독 번호가 같은 구독끼리 프레임을 한
 * 번 만들고 바이너리 프레임으로 쓴다. 본문 JSON과 {@code content-type}은 그대로이고 {@code message-id}만 묶음마다 하나다(STOMP 1.2는 메시지마다 고유하기만 요구한다).
 *
 * <p><b>세션 붙잡기.</b> Spring은 세션을 밖에 내주지 않으므로 Spring 처리기 앞에 감싸개({@link WebSocketHandlerDecoratorFactory})를 둔다. 연결되면 세션을
 * {@link ConcurrentWebSocketSessionDecorator}로 감싸 표에 넣고, 감싼 세션을 Spring 처리기에 넘긴다. Spring이 그 위를 한 번 더 감싸도 Spring의 쓰기와 여기의
 * 쓰기가 모두 이 감싸개를 지나 한 줄로 선다(같은 세션에 동시에 쓰면 Tomcat이 예외를 낸다). 보내기 한도는 Spring 기본값과 같다.
 *
 * <p><b>구독자 찾기.</b> 구독·해제·끊김 정리는 지금처럼 Simple Broker가 하고, 여기서는 그 구독 목록을 읽는다. 이 주소로 {@code convertAndSend}하는 곳은 없다.
 *
 * <p><b>보내기 스레드.</b> 세션을 세션 ID 해시로 {@value #SENDER_THREADS}묶음으로 나누고 묶음마다 스레드 하나가 차례로 쓴다. 같은 세션은 늘 같은 스레드가 쓰므로 묶음 순서가
 * 지켜지고(변경분 알림이라 순서가 바뀌면 화면이 옛 상태로 돌아간다), 느린 클라이언트 하나가 막아도 자기 묶음만 늦어진다. SockJS 세션은 바이너리를 보낼 수 없어 같은 프레임을 텍스트로 보낸다.
 */
@Slf4j
@Component
public class SeatBatchBroadcaster implements WebSocketHandlerDecoratorFactory, DisposableBean {
    /** 보내기 스레드 수. Spring 송신 풀 기본 크기(2 vCPU × 2)와 같다. */
    static final int SENDER_THREADS = 4;

    /** Spring {@code SubProtocolWebSocketHandler} 기본값과 같다. */
    private static final int SEND_TIME_LIMIT_MILLIS = 10 * 1000;

    private static final int SEND_BUFFER_SIZE_LIMIT = 512 * 1024;
    private static final String DESTINATION_FORMAT = "/topic/performance/%d/seats/batch";
    private static final byte[] EMPTY_PAYLOAD = new byte[0];

    private final ObjectProvider<AbstractBrokerMessageHandler> simpleBroker;
    private final JsonMapper jsonMapper;
    private final Counter frames;
    private final Counter sends;
    private final StompEncoder stompEncoder = new StompEncoder();
    private final String instanceId = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicLong batchSequence = new AtomicLong();
    private final Map<String, Target> sessions = new ConcurrentHashMap<>();
    private final ExecutorService[] senders = new ExecutorService[SENDER_THREADS];

    /**
     * Simple Broker는 메시지 브로커 설정이 만드는 bean이고 그 설정이 {@link WebSocketConfig}를 거쳐 이 bean을 쓰므로, 보낼 때 꺼내 쓴다. bean의 선언 타입이
     * {@link AbstractBrokerMessageHandler}라 이름으로 고른다.
     */
    public SeatBatchBroadcaster(
            @Qualifier("simpleBrokerMessageHandler") final ObjectProvider<AbstractBrokerMessageHandler> simpleBroker,
            final JsonMapper jsonMapper,
            final MeterRegistry meterRegistry) {
        this.simpleBroker = simpleBroker;
        this.jsonMapper = jsonMapper;
        this.frames = Counter.builder("booking.seat.batch.frames")
                .description("좌석 묶음 알림 STOMP 프레임을 만든 수(묶음 × 구독 번호)")
                .register(meterRegistry);
        this.sends = Counter.builder("booking.seat.batch.sends")
                .description("좌석 묶음 알림을 세션에 쓴 수")
                .register(meterRegistry);
        for (int i = 0; i < SENDER_THREADS; i++) {
            final String name = "seat-batch-sender-" + i;
            senders[i] = Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(runnable, name);
                thread.setDaemon(true);
                return thread;
            });
        }
    }

    @Override
    public WebSocketHandler decorate(final WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(final WebSocketSession session) throws Exception {
                final WebSocketSession serialized = new ConcurrentWebSocketSessionDecorator(
                        session, SEND_TIME_LIMIT_MILLIS, SEND_BUFFER_SIZE_LIMIT);
                sessions.put(
                        session.getId(),
                        new Target(serialized, WebSocketSessionDecorator.unwrap(session) instanceof SockJsSession));
                super.afterConnectionEstablished(serialized);
            }

            @Override
            public void afterConnectionClosed(final WebSocketSession session, final CloseStatus closeStatus)
                    throws Exception {
                sessions.remove(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    /** 회차 묶음을 그 회차 묶음 주소의 구독 세션마다 보낸다. 묶음 전송 스레드 하나가 부른다. */
    public void send(final long performanceId, final SeatStatusBatch batch) {
        final String destination = DESTINATION_FORMAT.formatted(performanceId);
        final MultiValueMap<String, String> subscriptions = subscriptionsOf(destination);
        if (subscriptions.isEmpty()) {
            return;
        }
        final byte[] body = jsonMapper.writeValueAsBytes(batch);
        final String messageId = instanceId + "-" + performanceId + "-" + batchSequence.incrementAndGet();
        final Map<String, Frame> framesBySubscription = new HashMap<>();
        final List<List<Delivery>> deliveries = new ArrayList<>(SENDER_THREADS);
        for (int i = 0; i < SENDER_THREADS; i++) {
            deliveries.add(new ArrayList<>());
        }
        subscriptions.forEach((sessionId, subscriptionIds) -> {
            final Target target = sessions.get(sessionId);
            if (target == null) {
                return;
            }
            for (final String subscriptionId : subscriptionIds) {
                final Frame frame = framesBySubscription.computeIfAbsent(
                        subscriptionId, id -> new Frame(encode(destination, id, messageId, body)));
                deliveries
                        .get(Math.floorMod(sessionId.hashCode(), SENDER_THREADS))
                        .add(new Delivery(target.session(), frame.messageFor(target.sockJs())));
            }
        });
        frames.increment(framesBySubscription.size());
        for (int i = 0; i < SENDER_THREADS; i++) {
            final List<Delivery> shard = deliveries.get(i);
            if (!shard.isEmpty()) {
                // ponytail: 큐 상한 없음. 보내기가 250ms 간격보다 오래 밀리면 메모리에 쌓인다. 상한이 필요하면 묶음 큐 길이를 지표로 먼저 본다.
                senders[i].execute(() -> deliver(shard));
            }
        }
    }

    @Override
    public void destroy() throws InterruptedException {
        for (final ExecutorService sender : senders) {
            sender.shutdown();
        }
        for (final ExecutorService sender : senders) {
            if (!sender.awaitTermination(5, TimeUnit.SECONDS)) {
                sender.shutdownNow();
            }
        }
    }

    private MultiValueMap<String, String> subscriptionsOf(final String destination) {
        final SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        accessor.setDestination(destination);
        final Message<byte[]> lookup = MessageBuilder.createMessage(EMPTY_PAYLOAD, accessor.getMessageHeaders());
        return ((SimpleBrokerMessageHandler) simpleBroker.getObject())
                .getSubscriptionRegistry()
                .findSubscriptions(lookup);
    }

    private byte[] encode(
            final String destination, final String subscriptionId, final String messageId, final byte[] body) {
        final StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.MESSAGE);
        headers.setDestination(destination);
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        headers.setSubscriptionId(subscriptionId);
        headers.setMessageId(messageId);
        return stompEncoder.encode(headers.getMessageHeaders(), body);
    }

    private void deliver(final List<Delivery> shard) {
        int delivered = 0;
        for (final Delivery delivery : shard) {
            try {
                delivery.session().sendMessage(delivery.message());
                delivered++;
            } catch (final IOException | RuntimeException e) {
                // 끊겼거나 보내기 한도를 넘은 세션이다. 감싸개가 세션을 닫으면 끊김 정리가 표에서 지운다.
                log.debug("좌석 묶음 알림을 세션 {}에 보내지 못했습니다.", delivery.session().getId(), e);
            }
        }
        sends.increment(delivered);
    }

    private record Target(WebSocketSession session, boolean sockJs) {}

    private record Delivery(WebSocketSession session, WebSocketMessage<?> message) {}

    /** 구독 번호 하나에 대한 프레임. 바이너리 메시지는 같은 배열을 감싸기만 하고, SockJS용 문자열은 처음 필요할 때 한 번 만든다. */
    private static final class Frame {
        private final byte[] bytes;
        private @Nullable String text;

        private Frame(final byte[] bytes) {
            this.bytes = bytes;
        }

        private WebSocketMessage<?> messageFor(final boolean sockJs) {
            if (!sockJs) {
                // 세션마다 새 BinaryMessage다. Tomcat이 읽으며 ByteBuffer 위치를 옮기므로 버퍼는 나눠 쓰지 않고 배열만 나눠 쓴다.
                return new BinaryMessage(bytes);
            }
            if (text == null) {
                text = new String(bytes, StandardCharsets.UTF_8);
            }
            return new TextMessage(text);
        }
    }
}
