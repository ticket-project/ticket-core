package com.ticket.booking.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.broker.DefaultSubscriptionRegistry;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompDecoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.sockjs.transport.SockJsSession;

import com.ticket.booking.seat.port.SeatStatusEvent.SeatStatusAction;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusBatch;
import com.ticket.booking.websocket.SeatStatusRelay.SeatStatusChange;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/** 묶음 알림 프레임을 구독 번호마다 한 번만 만들어, 순수 WebSocket 세션에는 바이너리로·SockJS 세션에는 텍스트로 같은 바이트를 보내는지 본다. */
@SuppressWarnings({"NonAsciiCharacters", "unchecked"})
class SeatBatchBroadcasterTest {
    private static final String DESTINATION = "/topic/performance/10/seats/batch";
    private static final SeatStatusBatch BATCH =
            new SeatStatusBatch(10L, List.of(new SeatStatusChange(1001L, 1L, SeatStatusAction.SELECTED)));

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final DefaultSubscriptionRegistry registry = new DefaultSubscriptionRegistry();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private SeatBatchBroadcaster broadcaster;
    private WebSocketHandler handler;

    @BeforeEach
    void setUp() {
        final SimpleBrokerMessageHandler simpleBroker = mock(SimpleBrokerMessageHandler.class);
        when(simpleBroker.getSubscriptionRegistry()).thenReturn(registry);
        final ObjectProvider<AbstractBrokerMessageHandler> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(simpleBroker);
        broadcaster = new SeatBatchBroadcaster(provider, jsonMapper, meterRegistry);
        handler = broadcaster.decorate(mock(WebSocketHandler.class));
    }

    @Test
    void 같은_구독_번호의_구독자는_한_번_만든_같은_프레임을_바이너리로_받는다() throws Exception {
        final WebSocketSession first = connect(mock(WebSocketSession.class), "s1", "sub-0");
        final WebSocketSession second = connect(mock(WebSocketSession.class), "s2", "sub-0");

        broadcaster.send(10L, BATCH);
        broadcaster.destroy();

        final ByteBuffer firstPayload = ((BinaryMessage) sent(first).getFirst()).getPayload();
        final ByteBuffer secondPayload = ((BinaryMessage) sent(second).getFirst()).getPayload();
        assertThat(firstPayload.array()).isSameAs(secondPayload.array());
        final Message<byte[]> frame = decode(bytes(firstPayload));
        final StompHeaderAccessor headers = StompHeaderAccessor.wrap(frame);
        assertThat(headers.getCommand()).isEqualTo(StompCommand.MESSAGE);
        assertThat(headers.getDestination()).isEqualTo(DESTINATION);
        assertThat(headers.getContentType()).isEqualTo(MimeTypeUtils.APPLICATION_JSON);
        assertThat(headers.getSubscriptionId()).isEqualTo("sub-0");
        assertThat(headers.getMessageId()).isNotBlank();
        assertThat(new String(frame.getPayload(), StandardCharsets.UTF_8))
                .isEqualTo(jsonMapper.writeValueAsString(BATCH));
        assertThat(meterRegistry.counter("booking.seat.batch.frames").count()).isEqualTo(1.0);
        assertThat(meterRegistry.counter("booking.seat.batch.sends").count()).isEqualTo(2.0);
    }

    @Test
    void 구독_번호가_다르면_번호마다_프레임을_하나씩_만들고_메시지_번호는_같다() throws Exception {
        final WebSocketSession first = connect(mock(WebSocketSession.class), "s1", "sub-0");
        final WebSocketSession second = connect(mock(WebSocketSession.class), "s2", "seats-0");

        broadcaster.send(10L, BATCH);
        broadcaster.destroy();

        final StompHeaderAccessor firstHeaders = headers(sent(first).getFirst());
        final StompHeaderAccessor secondHeaders = headers(sent(second).getFirst());
        assertThat(firstHeaders.getSubscriptionId()).isEqualTo("sub-0");
        assertThat(secondHeaders.getSubscriptionId()).isEqualTo("seats-0");
        assertThat(firstHeaders.getMessageId()).isEqualTo(secondHeaders.getMessageId());
        assertThat(meterRegistry.counter("booking.seat.batch.frames").count()).isEqualTo(2.0);
    }

    @Test
    void SockJS_세션은_같은_프레임을_텍스트로_받는다() throws Exception {
        final WebSocketSession raw = connect(mock(WebSocketSession.class), "s1", "sub-0");
        final WebSocketSession sockJs = connect(mock(SockJsSession.class), "s2", "sub-0");

        broadcaster.send(10L, BATCH);
        broadcaster.destroy();

        final byte[] binary = bytes(((BinaryMessage) sent(raw).getFirst()).getPayload());
        final String text = ((TextMessage) sent(sockJs).getFirst()).getPayload();
        assertThat(text.getBytes(StandardCharsets.UTF_8)).isEqualTo(binary);
    }

    @Test
    void 끊긴_세션에는_보내지_않는다() throws Exception {
        final WebSocketSession session = connect(mock(WebSocketSession.class), "s1", "sub-0");
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        broadcaster.send(10L, BATCH);
        broadcaster.destroy();

        verify(session, never()).sendMessage(any());
    }

    @Test
    void 같은_세션에_연달아_보낸_묶음은_보낸_순서대로_간다() throws Exception {
        final WebSocketSession session = connect(mock(WebSocketSession.class), "s1", "sub-0");
        final List<SeatStatusBatch> batches = List.of(
                new SeatStatusBatch(10L, List.of(new SeatStatusChange(1001L, 1L, SeatStatusAction.SELECTED))),
                new SeatStatusBatch(10L, List.of(new SeatStatusChange(1001L, 1L, SeatStatusAction.DESELECTED))),
                new SeatStatusBatch(10L, List.of(new SeatStatusChange(1001L, 1L, SeatStatusAction.HELD))));

        batches.forEach(batch -> broadcaster.send(10L, batch));
        broadcaster.destroy();

        assertThat(sent(session))
                .extracting(message -> new String(
                        decode(bytes(((BinaryMessage) message).getPayload())).getPayload(), StandardCharsets.UTF_8))
                .containsExactlyElementsOf(
                        batches.stream().map(jsonMapper::writeValueAsString).toList());
    }

    @Test
    void 구독자가_없으면_프레임을_만들지_않는다() throws Exception {
        broadcaster.send(10L, BATCH);
        broadcaster.destroy();

        assertThat(meterRegistry.counter("booking.seat.batch.frames").count()).isZero();
    }

    private WebSocketSession connect(final WebSocketSession session, final String id, final String subscriptionId)
            throws Exception {
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(session);
        final SimpMessageHeaderAccessor subscribe = SimpMessageHeaderAccessor.create(SimpMessageType.SUBSCRIBE);
        subscribe.setSessionId(id);
        subscribe.setSubscriptionId(subscriptionId);
        subscribe.setDestination(DESTINATION);
        registry.registerSubscription(MessageBuilder.createMessage(new byte[0], subscribe.getMessageHeaders()));
        return session;
    }

    private static List<WebSocketMessage<?>> sent(final WebSocketSession session) throws Exception {
        final ArgumentCaptor<WebSocketMessage<?>> captor = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(session, atLeastOnce()).sendMessage(captor.capture());
        return captor.getAllValues();
    }

    private static StompHeaderAccessor headers(final WebSocketMessage<?> message) {
        return StompHeaderAccessor.wrap(decode(bytes(((BinaryMessage) message).getPayload())));
    }

    private static Message<byte[]> decode(final byte[] frame) {
        return new StompDecoder().decode(ByteBuffer.wrap(frame)).getFirst();
    }

    private static byte[] bytes(final ByteBuffer buffer) {
        final ByteBuffer copy = buffer.duplicate();
        final byte[] bytes = new byte[copy.remaining()];
        copy.get(bytes);
        return bytes;
    }
}
